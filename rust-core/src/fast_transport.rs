//! High-speed native TCP printer streamer for RAW (9100).
//!
//! Tuned specifically for ASUS / Padavan `p910nd` routers and network printers:
//! - 32 KiB streaming chunks (optimal for Wi-Fi MTU & small router USB buffers)
//! - 120s write timeout to survive slow color inkjet USB backpressure without aborting
//! - Continuous non-blocking back-channel drain to prevent TCP RST mid-page
//! - Distinguishes connect failure (0 bytes sent -> safe to fallback) from mid-stream error
//!   (>0 bytes sent -> never re-sends a duplicate job / blank page!)

use std::fs::File;
use std::io::{self, Read, Write};
use std::net::{Shutdown, TcpStream, ToSocketAddrs};
use std::time::{Duration, Instant};

const STREAM_CHUNK_SIZE: usize = 32 * 1024;

#[derive(Debug)]
pub enum StreamError {
    /// Failed before transmitting any print bytes (safe to try fallback protocol/endpoint)
    ConnectFailed(io::Error),
    /// Failed after transmitting >0 bytes (do NOT blindly resend duplicate job)
    MidStreamFailed(io::Error),
}

/// Streams a local file directly to a RAW TCP printer (e.g. port 9100).
/// Returns total bytes transmitted on success.
pub fn stream_file_raw_tcp(
    file_path: &str,
    host: &str,
    port: u16,
    connect_timeout_ms: u64,
) -> Result<u64, StreamError> {
    let mut file = File::open(file_path).map_err(StreamError::ConnectFailed)?;

    let addr = format!("{}:{}", host, port)
        .to_socket_addrs()
        .map_err(StreamError::ConnectFailed)?
        .next()
        .ok_or_else(|| {
            StreamError::ConnectFailed(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Cannot resolve printer host",
            ))
        })?;

    let mut stream = TcpStream::connect_timeout(
        &addr,
        Duration::from_millis(connect_timeout_ms.max(2000)),
    )
    .map_err(StreamError::ConnectFailed)?;

    let _ = stream.set_nodelay(true);
    let _ = stream.set_write_timeout(Some(Duration::from_secs(120)));
    let _ = stream.set_read_timeout(Some(Duration::from_millis(50)));

    let mut drain_sock = stream.try_clone().ok();
    if let Some(ref ds) = drain_sock {
        let _ = ds.set_nonblocking(true);
    }

    let mut buf = vec![0u8; STREAM_CHUNK_SIZE];
    let mut drain_buf = [0u8; 4096];
    let mut total_sent: u64 = 0;

    loop {
        let n = file.read(&mut buf).map_err(|e| {
            if total_sent == 0 {
                StreamError::ConnectFailed(e)
            } else {
                StreamError::MidStreamFailed(e)
            }
        })?;
        if n == 0 {
            break;
        }
        stream.write_all(&buf[..n]).map_err(|e| {
            if total_sent == 0 {
                StreamError::ConnectFailed(e)
            } else {
                StreamError::MidStreamFailed(e)
            }
        })?;
        total_sent += n as u64;

        // Drain any back-channel status bytes so router TCP receive window never blocks
        if let Some(ref mut ds) = drain_sock {
            while let Ok(read_n) = ds.read(&mut drain_buf) {
                if read_n == 0 {
                    break;
                }
            }
        }
    }

    stream.flush().map_err(StreamError::MidStreamFailed)?;
    let _ = stream.shutdown(Shutdown::Write);

    // Gracefully drain back-channel up to 1.5s until router closes cleanly (avoids TCP RST)
    if let Some(ref mut ds) = drain_sock {
        let deadline = Instant::now() + Duration::from_millis(1500);
        while Instant::now() < deadline {
            match ds.read(&mut drain_buf) {
                Ok(0) => break, // Clean EOF from printer/router
                Ok(_) => continue,
                Err(ref e) if e.kind() == io::ErrorKind::WouldBlock => {
                    std::thread::sleep(Duration::from_millis(40));
                }
                Err(_) => break,
            }
        }
    }

    Ok(total_sent)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;
    use std::thread;

    #[test]
    fn test_stream_file_raw_tcp_loopback() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();

        let payload = vec![0x5Au8; 300_000];
        let tmp_path = std::env::temp_dir().join("printerone_rust_test_stream.prn");
        std::fs::write(&tmp_path, &payload).unwrap();

        let server = thread::spawn(move || {
            let (mut conn, _) = listener.accept().unwrap();
            let mut received = Vec::new();
            conn.read_to_end(&mut received).unwrap();
            received.len()
        });

        let sent = stream_file_raw_tcp(tmp_path.to_str().unwrap(), "127.0.0.1", port, 3000).unwrap();
        let recv_len = server.join().unwrap();
        let _ = std::fs::remove_file(&tmp_path);

        assert_eq!(sent as usize, payload.len());
        assert_eq!(recv_len, payload.len());
    }
}
