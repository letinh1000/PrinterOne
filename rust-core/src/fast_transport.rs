//! High-speed native TCP printer streamer for RAW (9100) and LPR (515).
//!
//! Uses 256 KiB streaming buffers, TCP_NODELAY, and non-blocking back-channel draining
//! to prevent p910nd / ASUS / Padavan router stalls during multi-megabyte print jobs.

use std::fs::File;
use std::io::{self, Read, Write};
use std::net::{Shutdown, TcpStream, ToSocketAddrs};
use std::time::Duration;

const STREAM_CHUNK_SIZE: usize = 256 * 1024;

/// Streams a local file directly to a RAW TCP printer (e.g. port 9100) at native wire speed.
/// Returns total bytes transmitted on success.
pub fn stream_file_raw_tcp(
    file_path: &str,
    host: &str,
    port: u16,
    connect_timeout_ms: u64,
) -> io::Result<u64> {
    let mut file = File::open(file_path)?;

    let addr = format!("{}:{}", host, port)
        .to_socket_addrs()?
        .next()
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "Cannot resolve printer host"))?;

    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_millis(connect_timeout_ms.max(2000)))?;
    let _ = stream.set_nodelay(true);
    let _ = stream.set_write_timeout(Some(Duration::from_secs(30)));
    let _ = stream.set_read_timeout(Some(Duration::from_millis(10)));

    // Clone socket handle for non-blocking drain of bidirectional printer status bytes
    let mut drain_sock = stream.try_clone().ok();
    if let Some(ref ds) = drain_sock {
        let _ = ds.set_nonblocking(true);
    }

    let mut buf = vec![0u8; STREAM_CHUNK_SIZE];
    let mut drain_buf = [0u8; 4096];
    let mut total_sent: u64 = 0;

    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        stream.write_all(&buf[..n])?;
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

    stream.flush()?;
    let _ = stream.shutdown(Shutdown::Write);

    // Brief final drain so p910nd finishes flushing USB buffer cleanly
    if let Some(ref mut ds) = drain_sock {
        for _ in 0..3 {
            match ds.read(&mut drain_buf) {
                Ok(0) => break,
                Ok(_) => continue,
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
