//! High-speed native TCP printer streamer for RAW (9100).
//!
//! Tuned specifically for ASUS / Padavan `p910nd` routers and network printers:
//! - 32 KiB streaming chunks (optimal for Wi-Fi MTU & small router USB buffers)
//! - 120s blocking write timeout (NEVER sets O_NONBLOCK on dup'd fd, avoiding Linux EAGAIN/WouldBlock!)
//! - Dedicated background blocking drain thread for bidirectional p910nd status bytes
//! - Distinguishes connect failure (0 bytes sent -> safe to fallback) from mid-stream error
//!   (>0 bytes sent -> never re-sends a duplicate job / blank page!)

use std::fs::File;
use std::io::{self, Read, Write};
use std::net::{Shutdown, TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;
use std::time::Duration;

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
    let _ = stream.set_read_timeout(Some(Duration::from_millis(1200)));

    let write_done = Arc::new(AtomicBool::new(false));
    let drain_done_flag = Arc::clone(&write_done);

    // Spawn a dedicated blocking drain thread (NEVER call set_nonblocking on dup'd Linux socket!)
    // so bidirectional p910nd status bytes are continuously drained without affecting blocking writes.
    let drain_handle = stream.try_clone().ok().map(|mut ds| {
        thread::spawn(move || {
            let mut drain_buf = [0u8; 4096];
            loop {
                match ds.read(&mut drain_buf) {
                    Ok(0) => break, // Clean EOF from router/printer
                    Ok(_) => continue,
                    Err(ref e) if e.kind() == io::ErrorKind::Interrupted => continue,
                    Err(ref e)
                        if e.kind() == io::ErrorKind::WouldBlock
                            || e.kind() == io::ErrorKind::TimedOut =>
                    {
                        if drain_done_flag.load(Ordering::Relaxed) {
                            break;
                        }
                        continue;
                    }
                    Err(_) => break,
                }
            }
        })
    });

    let mut buf = vec![0u8; STREAM_CHUNK_SIZE];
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
        let mut written = 0;
        while written < n {
            match stream.write(&buf[written..n]) {
                Ok(0) => {
                    return Err(StreamError::MidStreamFailed(io::Error::new(
                        io::ErrorKind::WriteZero,
                        "Printer closed connection during write",
                    )));
                }
                Ok(w) => {
                    written += w;
                    total_sent += w as u64;
                }
                Err(ref e) if e.kind() == io::ErrorKind::Interrupted => continue,
                Err(e) => {
                    return Err(if total_sent == 0 {
                        StreamError::ConnectFailed(e)
                    } else {
                        StreamError::MidStreamFailed(e)
                    });
                }
            }
        }
    }

    stream.flush().map_err(StreamError::MidStreamFailed)?;
    // Signal EOF to printer/p910nd so it finishes flushing USB buffer and closes its write side
    write_done.store(true, Ordering::Relaxed);
    let _ = stream.shutdown(Shutdown::Write);

    // Wait briefly (at most 1.2s read_timeout) for drain thread to see router EOF cleanly
    if let Some(handle) = drain_handle {
        drop(stream);
        let _ = handle.join();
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
