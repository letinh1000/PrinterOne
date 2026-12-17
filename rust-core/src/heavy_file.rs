//! Fast zero-OOM heavy file inspector for Android.
//!
//! Reads arbitrarily large files (50MB–500MB+ PDFs or raw prints) using a fixed 256 KiB
//! native stack/heap buffer to detect true file format via magic bytes and estimate PDF page count
//! without touching Dalvik/ART JVM heap.

use std::fs::File;
use std::io::{self, Read};

#[derive(Debug, Clone)]
pub struct HeavyFileReport {
    pub detected_type: &'static str, // "PDF", "JPEG", "PNG", "WEBP", "BMP", "GIF", "PRN", "UNKNOWN"
    pub size_bytes: u64,
    pub estimated_pdf_pages: u32,
}

impl HeavyFileReport {
    pub fn to_pipe_string(&self) -> String {
        format!("{}|{}|{}", self.detected_type, self.size_bytes, self.estimated_pdf_pages)
    }
}

pub fn inspect_heavy_file(path: &str) -> io::Result<HeavyFileReport> {
    let mut file = File::open(path)?;
    let size_bytes = file.metadata()?.len();

    let mut header = [0u8; 32];
    let n = file.read(&mut header)?;
    let h = &header[..n];

    let detected_type = detect_magic(h);
    let mut estimated_pdf_pages: u32 = 0;

    if detected_type == "PDF" {
        // Stream-scan file in 256 KiB chunks for `/Type /Page` (excluding `/Pages`)
        let mut buf = vec![0u8; 256 * 1024];
        let mut tail = Vec::<u8>::with_capacity(32);
        // Count in header first
        estimated_pdf_pages += count_pdf_page_markers(h);
        if n > 16 {
            tail.extend_from_slice(&h[n - 16..]);
        } else {
            tail.extend_from_slice(h);
        }

        loop {
            let read_n = file.read(&mut buf)?;
            if read_n == 0 {
                break;
            }
            // Check boundary overlap
            let overlap_len = tail.len();
            if overlap_len > 0 {
                let mut bridge = Vec::with_capacity(overlap_len + 16.min(read_n));
                bridge.extend_from_slice(&tail);
                bridge.extend_from_slice(&buf[..16.min(read_n)]);
                estimated_pdf_pages += count_pdf_page_markers(&bridge);
            }
            estimated_pdf_pages += count_pdf_page_markers(&buf[..read_n]);

            tail.clear();
            let keep = 16.min(read_n);
            tail.extend_from_slice(&buf[read_n - keep..read_n]);
        }
    }

    Ok(HeavyFileReport {
        detected_type,
        size_bytes,
        estimated_pdf_pages,
    })
}

fn detect_magic(h: &[u8]) -> &'static str {
    if h.len() >= 4 && &h[0..4] == b"%PDF" {
        return "PDF";
    }
    if h.len() >= 3 && h[0] == 0xFF && h[1] == 0xD8 && h[2] == 0xFF {
        return "JPEG";
    }
    if h.len() >= 8 && &h[0..8] == b"\x89PNG\r\n\x1A\n" {
        return "PNG";
    }
    if h.len() >= 12 && &h[0..4] == b"RIFF" && &h[8..12] == b"WEBP" {
        return "WEBP";
    }
    if h.len() >= 2 && &h[0..2] == b"BM" {
        return "BMP";
    }
    if h.len() >= 6 && (&h[0..6] == b"GIF89a" || &h[0..6] == b"GIF87a") {
        return "GIF";
    }
    if h.len() >= 4 && (h[0] == 0x1B || &h[0..4] == b"<?xm") {
        return "PRN";
    }
    "UNKNOWN"
}

fn count_pdf_page_markers(data: &[u8]) -> u32 {
    let needle = b"/Type";
    let mut count = 0u32;
    let mut i = 0;
    while i + 10 < data.len() {
        if &data[i..i + 5] == needle {
            let mut j = i + 5;
            while j < data.len() && (data[j] == b' ' || data[j] == b'\r' || data[j] == b'\n' || data[j] == b'\t') {
                j += 1;
            }
            if j + 5 <= data.len() && &data[j..j + 5] == b"/Page" {
                let next = if j + 5 < data.len() { data[j + 5] } else { b' ' };
                // Exclude `/Pages`
                if next != b's' && next != b'S' {
                    count += 1;
                }
            }
            i = j;
        } else {
            i += 1;
        }
    }
    count
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_heavy_file_pdf_detection() {
        let tmp = std::env::temp_dir().join("printerone_rust_test_magic.bin");
        let sample = b"%PDF-1.7\n1 0 obj << /Type /Pages /Count 2 >> endobj\n2 0 obj << /Type /Page >> endobj\n3 0 obj << /Type/Page >> endobj\n";
        std::fs::write(&tmp, sample).unwrap();

        let report = inspect_heavy_file(tmp.to_str().unwrap()).unwrap();
        let _ = std::fs::remove_file(&tmp);

        assert_eq!(report.detected_type, "PDF");
        assert_eq!(report.size_bytes as usize, sample.len());
        assert_eq!(report.estimated_pdf_pages, 2);
    }
}
