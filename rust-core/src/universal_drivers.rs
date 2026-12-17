//! Universal high-speed Rust printer driver encoders for PrinterOne Android NDK.
//!
//! Covers 11 major printer protocols (40+ driver families / 100+ models):
//!  1  = PCL 5 / 5e / 5c (HP LaserJet, Brother, Canon, Ricoh, Lexmark, Pantum)
//!  2  = PostScript Level 2 / BR-Script / KPDL (Brother, Kyocera, HP, Xerox)
//!  3  = Brother Laser GDI `brlaser` (HL-1110/1200/2130/L2300D/L2321D, DCP-1510/L2520D, MFC-L2700D)
//!  4  = Epson ESC/P 24-pin Dot Matrix (LQ-310, LQ-300+II, LQ-350, LQ-590, LQ-2190)
//!  5  = Zebra ZPL II (`^GFA` ASCII-Hex, ZD220/420/620, GK420, ZT230/410, Honeywell, Bixolon)
//!  6  = Zebra / Eltron EPL2 (`GW` binary 0=black, LP2844, TLP2844, GC420d)
//!  7  = CPCL (`EG` hex, Zebra QLn/ZQ/RW420, HPRT, Bixolon SPP, Rongta RPP)
//!  8  = Godex EZPL (`Q` binary 1=black, G500, G300, EZ1100+, RT200/700)
//!  9  = Brother QL Raster (300 dpi, 90-byte 720-dot head, QL-500 -> QL-820NWB)
//!  10 = IEEE PWG-Raster (`RaS2` sGray 8-bit PackBits, modern driverless USB/LAN)
//!  11 = PCL 3 / PCL 4 (HP DeskJet / OfficeJet / legacy LaserJet III..2200)

use crate::color_photo::{build_tone_lut, packbits_compress, DITHER_ORDERED_BAYER, DITHER_THRESHOLD};

pub const DRIVER_PCL5: i32 = 1;
pub const DRIVER_POSTSCRIPT: i32 = 2;
pub const DRIVER_BROTHER_BRLASER: i32 = 3;
pub const DRIVER_EPSON_ESCP24: i32 = 4;
pub const DRIVER_ZPL: i32 = 5;
pub const DRIVER_EPL2: i32 = 6;
pub const DRIVER_CPCL: i32 = 7;
pub const DRIVER_EZPL: i32 = 8;
pub const DRIVER_BROTHER_QL: i32 = 9;
pub const DRIVER_PWG_RASTER: i32 = 10;
pub const DRIVER_PCL3: i32 = 11;

const BAYER_4X4: [[i32; 4]; 4] = [
    [8, 136, 40, 168],
    [200, 72, 232, 104],
    [56, 184, 24, 152],
    [248, 120, 216, 88],
];

/// Dithers ARGB pixels into packed 1-bit rows (MSB first).
/// If `zero_is_black` is true, 0 bit = black dot and 1 bit = white (TSPL / EPL2).
fn dither_1bpp(
    argb: &[i32],
    w: usize,
    h: usize,
    dither_mode: i32,
    brightness: i32,
    darkness: i32,
    contrast: i32,
    zero_is_black: bool,
) -> (Vec<u8>, usize) {
    let stride = (w + 7) / 8;
    let fill = if zero_is_black { 0xFFu8 } else { 0x00u8 };
    let mut out = vec![fill; stride * h];
    let tone = build_tone_lut(brightness, darkness, contrast);

    let use_fs = dither_mode != DITHER_ORDERED_BAYER && dither_mode != DITHER_THRESHOLD;
    let mut err_cur = vec![0i32; w + 2];
    let mut err_nxt = vec![0i32; w + 2];

    for y in 0..h {
        let row_in = &argb[y * w..(y + 1) * w];
        let row_out = &mut out[y * stride..(y + 1) * stride];
        let bayer = &BAYER_4X4[y & 3];
        let rev = use_fs && (y & 1) == 1;
        let dir: isize = if rev { -1 } else { 1 };

        for step in 0..w {
            let x = if rev { w - 1 - step } else { step };
            let px = row_in[x] as u32;
            let r = tone[((px >> 16) & 0xFF) as usize] as i32;
            let g = tone[((px >> 8) & 0xFF) as usize] as i32;
            let b = tone[(px & 0xFF) as usize] as i32;
            let ink = (255 - ((77 * r + 150 * g + 29 * b) >> 8)).clamp(0, 255);

            let is_black = if use_fs {
                let ex = x + 1;
                let v = ink + (err_cur[ex] >> 4);
                let (dot, e) = if v >= 128 { (true, v - 255) } else { (false, v) };
                if e != 0 {
                    let e1 = (ex as isize + dir) as usize;
                    let em1 = (ex as isize - dir) as usize;
                    err_cur[e1] += e * 7;
                    err_nxt[em1] += e * 3;
                    err_nxt[ex] += e * 5;
                    err_nxt[e1] += e;
                }
                dot
            } else if dither_mode == DITHER_ORDERED_BAYER {
                ink > bayer[x & 3]
            } else {
                ink >= 128
            };

            if is_black {
                let bit = 0x80u8 >> (x & 7);
                if zero_is_black {
                    row_out[x >> 3] &= !bit;
                } else {
                    row_out[x >> 3] |= bit;
                }
            }
        }

        if use_fs {
            std::mem::swap(&mut err_cur, &mut err_nxt);
            err_nxt.fill(0);
        }
    }

    (out, stride)
}

fn push_hex(out: &mut Vec<u8>, bytes: &[u8]) {
    const HEX: &[u8; 16] = b"0123456789ABCDEF";
    out.reserve(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize]);
        out.push(HEX[(b & 0x0F) as usize]);
    }
}

/// Encodes a single page (ARGB pixels) into the selected universal printer protocol.
/// `is_first_page` emits job header; `is_last_page` emits job trailer/cut/UEL.
pub fn encode_universal_page(
    driver_id: i32,
    argb: &[i32],
    w: usize,
    h: usize,
    dpi: usize,
    is_first_page: bool,
    is_last_page: bool,
    dither_mode: i32,
    brightness: i32,
    darkness: i32,
    contrast: i32,
) -> Vec<u8> {
    if w == 0 || h == 0 || argb.len() < w * h {
        return Vec::new();
    }

    let mut out = Vec::with_capacity((w * h) / 4);

    match driver_id {
        DRIVER_PCL5 | DRIVER_PCL3 => {
            let (mono, stride) = dither_1bpp(argb, w, h, dither_mode, brightness, darkness, contrast, false);
            if is_first_page {
                if driver_id == DRIVER_PCL5 {
                    out.extend_from_slice(b"\x1B%-12345X@PJL ENTER LANGUAGE=PCL\r\n\x1BE");
                } else {
                    out.extend_from_slice(b"\x1BE");
                }
            }
            // A4 paper (26), portrait, resolution, start raster graphics, PackBits (mode 2)
            out.extend_from_slice(format!("\x1B&l26A\x1B&l0O\x1B*t{}R\x1B*r1A\x1B*b2M", dpi).as_bytes());
            let mut rle = Vec::with_capacity(stride + 64);
            for y in 0..h {
                let row = &mono[y * stride..(y + 1) * stride];
                let mut eff = stride;
                while eff > 0 && row[eff - 1] == 0 {
                    eff -= 1;
                }
                rle.clear();
                if eff > 0 {
                    packbits_compress(&row[..eff], &mut rle);
                }
                out.extend_from_slice(format!("\x1B*b{}W", rle.len()).as_bytes());
                out.extend_from_slice(&rle);
            }
            out.extend_from_slice(b"\x1B*rB\x0C");
            if is_last_page {
                if driver_id == DRIVER_PCL5 {
                    out.extend_from_slice(b"\x1BE\x1B%-12345X");
                } else {
                    out.extend_from_slice(b"\x1BE");
                }
            }
        }

        DRIVER_POSTSCRIPT => {
            let (mono, stride) = dither_1bpp(argb, w, h, dither_mode, brightness, darkness, contrast, false);
            if is_first_page {
                out.extend_from_slice(b"%!PS-Adobe-3.0\n%%LanguageLevel: 2\n%%Pages: (atend)\n");
            }
            let pt_w = (w as f64) * 72.0 / (dpi.max(72) as f64);
            let pt_h = (h as f64) * 72.0 / (dpi.max(72) as f64);
            out.extend_from_slice(
                format!(
                    "<< /PageSize [595.28 841.89] /Duplex false /NumCopies 1 >> setpagedevice\nsave gsave\n\
                     18 18 translate\n{:.2} {:.2} scale\n/DeviceGray setcolorspace\n\
                     << /ImageType 1 /Width {} /Height {} /BitsPerComponent 1 /Decode [1 0]\n\
                     /ImageMatrix [{} 0 0 -{} 0 {}]\n/DataSource currentfile /ASCIIHexDecode filter >> image\n",
                    pt_w.min(559.0),
                    pt_h.min(805.0),
                    w,
                    h,
                    w,
                    h,
                    h
                )
                .as_bytes(),
            );
            for y in 0..h {
                let row = &mono[y * stride..(y + 1) * stride];
                push_hex(&mut out, row);
                out.push(b'\n');
            }
            out.extend_from_slice(b">\ngrestore restore showpage\n");
            if is_last_page {
                out.extend_from_slice(b"%%EOF\n");
            }
        }

        DRIVER_BROTHER_BRLASER => {
            // Brother HL/DCP/MFC brlaser (PJL + 1030m RLE raster)
            let (mono, stride) = dither_1bpp(argb, w, h, dither_mode, brightness, darkness, contrast, false);
            if is_first_page {
                out.extend_from_slice(
                    format!(
                        "\x1B%-12345X@PJL\r\n@PJL SET MEDIATYPE=REGULAR\r\n@PJL SET PAPER=A4\r\n\
                         @PJL SET RESOLUTION={}\r\n@PJL ENTER LANGUAGE=PCL\r\n\x1BE",
                        dpi
                    )
                    .as_bytes(),
                );
            }
            out.extend_from_slice(format!("\x1B&l26A\x1B*t{}R\x1B*r1A\x1B*b1030m", dpi).as_bytes());
            let mut rle = Vec::with_capacity(stride + 64);
            for y in 0..h {
                let row = &mono[y * stride..(y + 1) * stride];
                let mut eff = stride;
                while eff > 0 && row[eff - 1] == 0 {
                    eff -= 1;
                }
                if eff == 0 {
                    // Empty line in brlaser 1030m: 0x0000 length (0 bytes)
                    out.extend_from_slice(b"\x1B*b0W");
                } else {
                    rle.clear();
                    packbits_compress(&row[..eff], &mut rle);
                    out.extend_from_slice(format!("\x1B*b{}W", rle.len()).as_bytes());
                    out.extend_from_slice(&rle);
                }
            }
            out.extend_from_slice(b"\x1B*rB\x0C");
            if is_last_page {
                out.extend_from_slice(b"\x1BE\x1B%-12345X");
            }
        }

        DRIVER_EPSON_ESCP24 => {
            // Epson ESC/P 24-pin 180x180 dpi graphics (ESC * 39)
            let cols = w.min(1440);
            let (mono, stride) = dither_1bpp(argb, w, h, dither_mode, brightness, darkness, contrast, false);
            if is_first_page {
                // ESC @ (init), ESC 3 24 (24/180 in line spacing)
                out.extend_from_slice(&[0x1B, 0x40, 0x1B, 0x33, 24]);
            }
            let mut band = vec![0u8; cols * 3];
            let mut y = 0;
            while y < h {
                band.fill(0);
                let mut last_nonzero_col = 0usize;
                for pin in 0..24 {
                    let py = y + pin;
                    if py >= h {
                        break;
                    }
                    let row = &mono[py * stride..(py + 1) * stride];
                    let byte_off = pin / 8;
                    let bit_mask = 0x80u8 >> (pin % 8);
                    for x in 0..cols {
                        if (row[x >> 3] & (0x80u8 >> (x & 7))) != 0 {
                            band[x * 3 + byte_off] |= bit_mask;
                            if x + 1 > last_nonzero_col {
                                last_nonzero_col = x + 1;
                            }
                        }
                    }
                }
                if last_nonzero_col > 0 {
                    // ESC * 39 nL nH
                    out.extend_from_slice(&[
                        0x1B,
                        0x2A,
                        39,
                        (last_nonzero_col & 0xFF) as u8,
                        ((last_nonzero_col >> 8) & 0xFF) as u8,
                    ]);
                    out.extend_from_slice(&band[..last_nonzero_col * 3]);
                }
                out.extend_from_slice(b"\r\n");
                y += 24;
            }
            out.push(0x0C); // Form Feed
            if is_last_page {
                out.extend_from_slice(&[0x1B, 0x40]);
            }
        }

        DRIVER_ZPL => {
            // Zebra ZPL II (^GFA ASCII-hex)
            let (mono, stride) = dither_1bpp(argb, w, h, dither_mode, brightness, darkness, contrast, false);
            let total = stride * h;
            out.extend_from_slice(
                format!("^XA^PW{}^LL{}^LH0,0^FO0,0^GFA,{},{},{},", stride * 8, h, total, total, stride)
                    .as_bytes(),
            );
            push_hex(&mut out, &mono);
            out.extend_from_slice(b"^FS^XZ\r\n");
        }

        DRIVER_EPL2 => {
            // Zebra / Eltron EPL2 (GW direct binary, 0 = black, 1 = white)
            let (mono, stride) = dither_1bpp(argb, w, h, dither_mode, brightness, darkness, contrast, true);
            out.extend_from_slice(
                format!("\nN\nq{}\nQ{},16\nGW0,0,{},{},", stride * 8, h, stride, h).as_bytes(),
            );
            out.extend_from_slice(&mono);
            out.extend_from_slice(b"\nP1\n");
        }

        DRIVER_CPCL => {
            // CPCL (EG expanded hex)
            let (mono, stride) = dither_1bpp(argb, w, h, dither_mode, brightness, darkness, contrast, false);
            out.extend_from_slice(
                format!("! 0 200 200 {} 1\r\nPW {}\r\nEG {} {} 0 0 ", h, stride * 8, stride, h).as_bytes(),
            );
            push_hex(&mut out, &mono);
            out.extend_from_slice(b"\r\nFORM\r\nPRINT\r\n");
        }

        DRIVER_EZPL => {
            // Godex EZPL (Q direct binary, 1 = black)
            let (mono, stride) = dither_1bpp(argb, w, h, dither_mode, brightness, darkness, contrast, false);
            let w_mm = ((stride * 8) * 254 / 2030).max(20);
            let h_mm = (h * 254 / 2030).max(20);
            out.extend_from_slice(
                format!("^Q{},2\r\n^W{}\r\n^H8\r\n^P1\r\n^S2\r\n^L\r\nQ0,0,{},{}\r\n", h_mm, w_mm, stride, h)
                    .as_bytes(),
            );
            out.extend_from_slice(&mono);
            out.extend_from_slice(b"\r\nE\r\n");
        }

        DRIVER_BROTHER_QL => {
            // Brother QL Raster (300 dpi, 90-byte / 720-dot head)
            const QL_BYTES: usize = 90;
            let (mono, stride) = dither_1bpp(argb, w.min(720), h, dither_mode, brightness, darkness, contrast, false);
            if is_first_page {
                out.resize(out.len() + 200, 0x00); // 200 NUL invalidate
                out.extend_from_slice(&[0x1B, 0x40, 0x1B, 0x69, 0x61, 0x01]); // ESC @ + ESC i a 01
            }
            let lines = h as u32;
            let iz: [u8; 13] = [
                0x1B, 0x69, 0x7A, 0x86, 0x0A, 62, 0x00,
                (lines & 0xFF) as u8,
                ((lines >> 8) & 0xFF) as u8,
                ((lines >> 16) & 0xFF) as u8,
                ((lines >> 24) & 0xFF) as u8,
                if is_first_page { 0x00 } else { 0x01 },
                0x00,
            ];
            out.extend_from_slice(&iz);
            out.extend_from_slice(&[
                0x1B, 0x69, 0x4D, 0x40,
                0x1B, 0x69, 0x4B, 0x08,
                0x1B, 0x69, 0x64, 0x23, 0x00,
                0x4D, 0x00,
            ]);
            let copy_len = stride.min(QL_BYTES);
            let pad_left = (QL_BYTES - copy_len) / 2;
            let mut ql_row = [0u8; QL_BYTES];
            for y in 0..h {
                let row = &mono[y * stride..(y + 1) * stride];
                if row.iter().all(|&b| b == 0) {
                    out.push(0x5A); // 'Z' zero-length blank raster line
                } else {
                    ql_row.fill(0);
                    ql_row[pad_left..pad_left + copy_len].copy_from_slice(&row[..copy_len]);
                    out.extend_from_slice(&[0x67, 0x00, QL_BYTES as u8]); // 'g' 00 90
                    out.extend_from_slice(&ql_row);
                }
            }
            out.push(if is_last_page { 0x1A } else { 0x0C });
        }

        DRIVER_PWG_RASTER => {
            // IEEE PWG-Raster (RaS2) sGray 8-bit PackBits
            let tone = build_tone_lut(brightness, darkness, contrast);
            if is_first_page {
                out.extend_from_slice(b"RaS2");
            }
            // 1796-byte PWG Page Header
            let mut hdr = vec![0u8; 1796];
            // HWResolution (offsets 276, 280)
            let d32 = (dpi as u32).to_be_bytes();
            hdr[276..280].copy_from_slice(&d32);
            hdr[280..284].copy_from_slice(&d32);
            // Width (372), Height (376), BitsPerColor=8 (384), BitsPerPixel=8 (388), BytesPerLine=w (392)
            hdr[372..376].copy_from_slice(&(w as u32).to_be_bytes());
            hdr[376..380].copy_from_slice(&(h as u32).to_be_bytes());
            hdr[384..388].copy_from_slice(&8u32.to_be_bytes());
            hdr[388..392].copy_from_slice(&8u32.to_be_bytes());
            hdr[392..396].copy_from_slice(&(w as u32).to_be_bytes());
            // ColorSpace = 18 (sGray) at offset 400, NumColors = 1 at offset 420
            hdr[400..404].copy_from_slice(&18u32.to_be_bytes());
            hdr[420..424].copy_from_slice(&1u32.to_be_bytes());
            out.extend_from_slice(&hdr);

            let mut gray_row = vec![255u8; w];
            for y in 0..h {
                let row_in = &argb[y * w..(y + 1) * w];
                for x in 0..w {
                    let px = row_in[x] as u32;
                    let r = tone[((px >> 16) & 0xFF) as usize] as u32;
                    let g = tone[((px >> 8) & 0xFF) as usize] as u32;
                    let b = tone[(px & 0xFF) as usize] as u32;
                    gray_row[x] = ((77 * r + 150 * g + 29 * b) >> 8) as u8;
                }
                out.push(0x00); // Repeat count = 0 (1 line)
                packbits_compress(&gray_row, &mut out);
            }
        }

        _ => {}
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_all_universal_drivers_produce_valid_frames() {
        let w = 64;
        let h = 48;
        let mut argb = vec![0xFFFF_FFFFu32 as i32; w * h];
        for y in 8..32 {
            for x in 8..56 {
                argb[y * w + x] = 0xFF20_2020u32 as i32;
            }
        }

        let pcl5 = encode_universal_page(DRIVER_PCL5, &argb, w, h, 300, true, true, 0, 0, 0, 0);
        assert!(pcl5.starts_with(b"\x1B%-12345X@PJL ENTER LANGUAGE=PCL"));

        let ps = encode_universal_page(DRIVER_POSTSCRIPT, &argb, w, h, 300, true, true, 0, 0, 0, 0);
        assert!(ps.starts_with(b"%!PS-Adobe-3.0"));
        assert!(ps.ends_with(b"%%EOF\n"));

        let br = encode_universal_page(DRIVER_BROTHER_BRLASER, &argb, w, h, 300, true, true, 0, 0, 0, 0);
        assert!(br.windows(7).any(|s| s == b"b1030m\x1B" || s == b"*b1030m"));

        let escp = encode_universal_page(DRIVER_EPSON_ESCP24, &argb, w, h, 180, true, true, 0, 0, 0, 0);
        assert!(escp.starts_with(&[0x1B, 0x40, 0x1B, 0x33, 24]));

        let zpl = encode_universal_page(DRIVER_ZPL, &argb, w, h, 203, true, true, 0, 0, 0, 0);
        assert!(zpl.starts_with(b"^XA^PW"));
        assert!(zpl.ends_with(b"^FS^XZ\r\n"));

        let epl = encode_universal_page(DRIVER_EPL2, &argb, w, h, 203, true, true, 0, 0, 0, 0);
        assert!(epl.starts_with(b"\nN\nq"));

        let cpcl = encode_universal_page(DRIVER_CPCL, &argb, w, h, 203, true, true, 0, 0, 0, 0);
        assert!(cpcl.starts_with(b"! 0 200 200 "));

        let ezpl = encode_universal_page(DRIVER_EZPL, &argb, w, h, 203, true, true, 0, 0, 0, 0);
        assert!(ezpl.starts_with(b"^Q"));

        let ql = encode_universal_page(DRIVER_BROTHER_QL, &argb, w, h, 300, true, true, 0, 0, 0, 0);
        assert_eq!(ql[200..206], [0x1B, 0x40, 0x1B, 0x69, 0x61, 0x01]);
        assert_eq!(*ql.last().unwrap(), 0x1A);

        let pwg = encode_universal_page(DRIVER_PWG_RASTER, &argb, w, h, 300, true, true, 0, 0, 0, 0);
        assert!(pwg.starts_with(b"RaS2"));
    }
}
