//! High-quality color photo printing pipeline & Canon PIXMA G1010 IJ Raster encoder.
//!
//! Features:
//! - Tone LUT (brightness, darkness, contrast) with pure-white (255) protection
//! - Clean Full-UCR RGB -> CMYK separation (guarantees 0 Cyan on warm skin tones, no muddy darks)
//! - Inkjet dot-gain gamma lift (0.84) + natural saturation for bright, true-to-life color photos
//! - Continuous cross-stripe error buffer state (100% seamless across 64-row memory-safe stripes)
//! - Serpentine Floyd-Steinberg & Serpentine Jarvis-Judice-Ninke (JJN) dithering + PackBits RLE

const BAND_LINES: usize = 8;

const BAYER_4X4: [[i32; 4]; 4] = [
    [8, 136, 40, 168],
    [200, 72, 232, 104],
    [56, 184, 24, 152],
    [248, 120, 216, 88],
];

pub const DITHER_FLOYD_STEINBERG: i32 = 0;
pub const DITHER_ORDERED_BAYER: i32 = 1;
pub const DITHER_THRESHOLD: i32 = 2;
pub const DITHER_PHOTO_JJN: i32 = 3;

#[derive(Clone, Copy, Debug)]
pub struct CanonEncodeConfig {
    pub printer_width_px: usize,
    pub render_scale: usize, // 2 (300 DPI) or 4 (150 DPI)
    pub color_mode: bool,
    pub dither_mode: i32,
    pub brightness: i32, // -40..+40
    pub darkness: i32,   // -30..+30
    pub contrast: i32,   // -30..+30
    pub photo_enhance: bool,
}

/// Builds a 256-entry Tone LUT combining contrast, darkness, and brightness.
/// Preserves pure white (255) when brightness >= 0 so paper backgrounds stay clean.
pub fn build_tone_lut(brightness: i32, darkness: i32, contrast: i32) -> [u8; 256] {
    let mut lut = [0u8; 256];
    let c_factor = 1.0 + (contrast.clamp(-30, 30) as f32) / 45.0;
    let d_shift = (darkness.clamp(-30, 30) as f32) * 2.2;
    let b_shift = (brightness.clamp(-40, 40) as f32) * 2.55;

    for i in 0..255 {
        let v = ((i as f32 - 128.0) * c_factor + 128.0 - d_shift + b_shift).clamp(0.0, 255.0);
        lut[i] = v.round() as u8;
    }
    lut[255] = if brightness < 0 {
        (255.0 + b_shift).clamp(0.0, 255.0).round() as u8
    } else {
        255
    };
    lut
}

/// Builds a 256-entry inkjet dot-gain gamma lift LUT (0.84) for photo_enhance mode.
/// Plain paper absorbs ink and darkens midtones/shadows; lifting midtones keeps faces bright & clear.
fn build_gamma_lut() -> [u8; 256] {
    let mut lut = [0u8; 256];
    for i in 0..256 {
        let f = (i as f32) / 255.0;
        lut[i] = (f.powf(0.84) * 255.0).round().clamp(0.0, 255.0) as u8;
    }
    lut
}

/// Clean Full-UCR RGB -> CMYK conversion (0..255 per channel).
/// Guarantees at least one of C, M, Y is always 0, preventing muddy over-inking on plain paper.
#[inline]
fn rgb_to_cmyk_clean(r: u8, g: u8, b: u8, photo_enhance: bool, gamma_lut: &[u8; 256]) -> (i32, i32, i32, i32) {
    let (re, ge, be) = if photo_enhance {
        let rl = gamma_lut[r as usize] as i32;
        let gl = gamma_lut[g as usize] as i32;
        let bl = gamma_lut[b as usize] as i32;
        // Subtle +8% saturation boost on non-skin pixels; leave warm skin tones untouched
        let is_skin = rl > gl && gl > bl && (rl - bl) > 18;
        if is_skin {
            (rl, gl, bl)
        } else {
            let avg = (rl + gl + bl) / 3;
            (
                (rl + ((rl - avg) >> 4)).clamp(0, 255),
                (gl + ((gl - avg) >> 4)).clamp(0, 255),
                (bl + ((bl - avg) >> 4)).clamp(0, 255),
            )
        }
    } else {
        (r as i32, g as i32, b as i32)
    };

    let c_raw = 255 - re;
    let m_raw = 255 - ge;
    let y_raw = 255 - be;
    let min_cmy = c_raw.min(m_raw).min(y_raw);

    if min_cmy >= 254 {
        return (0, 0, 0, 255);
    }

    let (c, m, y) = if min_cmy > 0 {
        let denom = 255 - min_cmy;
        (
            ((c_raw - min_cmy) * 255) / denom,
            ((m_raw - min_cmy) * 255) / denom,
            ((y_raw - min_cmy) * 255) / denom,
        )
    } else {
        (c_raw, m_raw, y_raw)
    };

    // Slightly soften K ink in photo_enhance mode so shadow details don't crush to solid black
    let k = if photo_enhance {
        (min_cmy * 86) / 100
    } else {
        min_cmy
    };

    (c, m, y, k)
}

#[inline]
fn write_1bpp_dot(band: &mut [Vec<u8>], out_row_start: usize, render_scale: usize, x: usize) {
    if render_scale == 2 {
        let px0 = x << 1;
        let byte_idx = px0 >> 3;
        if byte_idx < band[0].len() {
            let mask = 0x03u8 << (6 - (px0 & 6));
            band[out_row_start][byte_idx] |= mask;
            band[out_row_start + 1][byte_idx] |= mask;
        }
    } else {
        let px0 = x << 2;
        let byte_idx = px0 >> 3;
        if byte_idx < band[0].len() {
            let mask = if (px0 & 4) == 0 { 0xF0u8 } else { 0x0Fu8 };
            for k in 0..render_scale {
                band[out_row_start + k][byte_idx] |= mask;
            }
        }
    }
}

#[inline]
fn write_2bpp_dot(
    band: &mut [Vec<u8>],
    out_row_start: usize,
    render_scale: usize,
    x: usize,
    level: u8,
) {
    if render_scale == 2 {
        let px0 = x << 1;
        let bi = px0 >> 2;
        if bi < band[0].len() {
            let pair = (level << 2) | level;
            let mask = if (px0 & 2) == 0 { pair << 4 } else { pair };
            band[out_row_start][bi] |= mask;
            band[out_row_start + 1][bi] |= mask;
        }
    } else {
        let px0 = x << 2;
        let bi = px0 >> 2;
        if bi < band[0].len() {
            let mask = (level << 6) | (level << 4) | (level << 2) | level;
            for k in 0..render_scale {
                band[out_row_start + k][bi] |= mask;
            }
        }
    }
}

#[inline]
fn write_esc_paren(out: &mut Vec<u8>, cmd: u8, data: &[u8]) {
    let len = data.len();
    out.push(0x1B);
    out.push(b'(');
    out.push(cmd);
    out.push((len & 0xFF) as u8);
    out.push(((len >> 8) & 0xFF) as u8);
    out.extend_from_slice(data);
}

#[inline]
fn write_vertical_skip(out: &mut Vec<u8>, mut lines: usize) {
    while lines > 0 {
        let chunk = lines.min(65535);
        write_esc_paren(out, b'e', &[((chunk >> 8) & 0xFF) as u8, (chunk & 0xFF) as u8]);
        lines -= chunk;
    }
}

pub fn packbits_compress(src: &[u8], out: &mut Vec<u8>) {
    let len = src.len();
    let mut i = 0;
    while i < len {
        let b = src[i];
        let mut run_len = 1;
        while i + run_len < len && run_len < 128 && src[i + run_len] == b {
            run_len += 1;
        }
        if run_len >= 3 {
            out.push((257 - run_len) as u8);
            out.push(b);
            i += run_len;
        } else {
            let lit_start = i;
            let mut lit_len = 0;
            while i < len && lit_len < 128 {
                if i + 2 < len && src[i] == src[i + 1] && src[i] == src[i + 2] {
                    break;
                }
                i += 1;
                lit_len += 1;
            }
            out.push((lit_len - 1) as u8);
            out.extend_from_slice(&src[lit_start..lit_start + lit_len]);
        }
    }
}

fn write_compressed_band(out: &mut Vec<u8>, band_lines: &[Vec<u8>], scratch: &mut Vec<u8>) {
    scratch.clear();
    for line in band_lines {
        let mut eff_len = line.len();
        while eff_len > 0 && line[eff_len - 1] == 0 {
            eff_len -= 1;
        }
        if eff_len > 0 {
            packbits_compress(&line[..eff_len], scratch);
        }
        scratch.push(0x80);
    }
    write_esc_paren(out, b'F', scratch);
}

#[inline]
fn diffuse_jjn(
    err_cur: &mut [i32],
    err_n1: &mut [i32],
    err_n2: &mut [i32],
    ex: usize,
    err: i32,
    dir: isize,
) {
    if err == 0 {
        return;
    }
    let e1 = (ex as isize + dir) as usize;
    let e2 = (ex as isize + dir * 2) as usize;
    let em1 = (ex as isize - dir) as usize;
    let em2 = (ex as isize - dir * 2) as usize;

    err_cur[e1] += err * 7;
    err_cur[e2] += err * 5;

    err_n1[em2] += err * 3;
    err_n1[em1] += err * 5;
    err_n1[ex] += err * 7;
    err_n1[e1] += err * 5;
    err_n1[e2] += err * 3;

    err_n2[em2] += err;
    err_n2[em1] += err * 3;
    err_n2[ex] += err * 5;
    err_n2[e1] += err * 3;
    err_n2[e2] += err;
}

#[inline]
fn diffuse_fs(err_cur: &mut [i32], err_n1: &mut [i32], ex: usize, err: i32, dir: isize) {
    if err == 0 {
        return;
    }
    let e1 = (ex as isize + dir) as usize;
    let em1 = (ex as isize - dir) as usize;
    err_cur[e1] += err * 7;
    err_n1[em1] += err * 3;
    err_n1[ex] += err * 5;
    err_n1[e1] += err;
}

/// Encodes a stripe of ARGB pixels into Canon PIXMA G1010 IJ Raster band commands.
/// `err_state` carries continuous error buffers across stripes (size `12 * (src_w + 4)`):
/// `[K0, K1, K2, C0, C1, C2, M0, M1, M2, Y0, Y1, Y2]`, eliminating any horizontal seam!
/// `y_offset` is the global row index on the page (for consistent Bayer & serpentine phase).
pub fn encode_canon_raster_bands(
    argb: &[i32],
    src_w: usize,
    src_h: usize,
    y_offset: usize,
    is_last_stripe: bool,
    cfg: CanonEncodeConfig,
    err_state: Option<&mut [i32]>,
) -> Vec<u8> {
    if src_w == 0 || src_h == 0 || argb.len() < src_w * src_h {
        return Vec::new();
    }

    let render_scale = if cfg.render_scale == 4 { 4 } else { 2 };
    let src_band_rows = BAND_LINES / render_scale;
    let bytes_1bpp = cfg.printer_width_px / 8;
    let bytes_2bpp = cfg.printer_width_px / 4;

    let tone_lut = build_tone_lut(cfg.brightness, cfg.darkness, cfg.contrast);
    let gamma_lut = build_gamma_lut();
    let use_jjn = cfg.dither_mode == DITHER_PHOTO_JJN;
    let use_fs = cfg.dither_mode == DITHER_FLOYD_STEINBERG;

    let mut band_k = vec![vec![0u8; bytes_1bpp]; BAND_LINES];
    let mut band_c = if cfg.color_mode { vec![vec![0u8; bytes_2bpp]; BAND_LINES] } else { Vec::new() };
    let mut band_m = if cfg.color_mode { vec![vec![0u8; bytes_2bpp]; BAND_LINES] } else { Vec::new() };
    let mut band_y = if cfg.color_mode { vec![vec![0u8; bytes_1bpp]; BAND_LINES] } else { Vec::new() };

    let err_len = src_w + 4;
    let expected_state_len = 12 * err_len;
    let mut err_k0 = vec![0i32; err_len];
    let mut err_k1 = vec![0i32; err_len];
    let mut err_k2 = vec![0i32; err_len];
    let mut err_c0 = if cfg.color_mode { vec![0i32; err_len] } else { Vec::new() };
    let mut err_c1 = if cfg.color_mode { vec![0i32; err_len] } else { Vec::new() };
    let mut err_c2 = if cfg.color_mode { vec![0i32; err_len] } else { Vec::new() };
    let mut err_m0 = if cfg.color_mode { vec![0i32; err_len] } else { Vec::new() };
    let mut err_m1 = if cfg.color_mode { vec![0i32; err_len] } else { Vec::new() };
    let mut err_m2 = if cfg.color_mode { vec![0i32; err_len] } else { Vec::new() };
    let mut err_y0 = if cfg.color_mode { vec![0i32; err_len] } else { Vec::new() };
    let mut err_y1 = if cfg.color_mode { vec![0i32; err_len] } else { Vec::new() };
    let mut err_y2 = if cfg.color_mode { vec![0i32; err_len] } else { Vec::new() };

    // Restore continuous error state from previous stripe
    if let Some(ref st) = err_state {
        if st.len() >= expected_state_len {
            err_k0.copy_from_slice(&st[0 * err_len..1 * err_len]);
            err_k1.copy_from_slice(&st[1 * err_len..2 * err_len]);
            err_k2.copy_from_slice(&st[2 * err_len..3 * err_len]);
            if cfg.color_mode {
                err_c0.copy_from_slice(&st[3 * err_len..4 * err_len]);
                err_c1.copy_from_slice(&st[4 * err_len..5 * err_len]);
                err_c2.copy_from_slice(&st[5 * err_len..6 * err_len]);
                err_m0.copy_from_slice(&st[6 * err_len..7 * err_len]);
                err_m1.copy_from_slice(&st[7 * err_len..8 * err_len]);
                err_m2.copy_from_slice(&st[8 * err_len..9 * err_len]);
                err_y0.copy_from_slice(&st[9 * err_len..10 * err_len]);
                err_y1.copy_from_slice(&st[10 * err_len..11 * err_len]);
                err_y2.copy_from_slice(&st[11 * err_len..12 * err_len]);
            }
        }
    }

    let mut out = Vec::with_capacity((src_w * src_h) / 4);
    let mut scratch = Vec::with_capacity(8192);
    let mut pending_skip_lines: usize = 0;

    let mut src_y = 0;
    while src_y < src_h {
        let mut band_has_data = false;

        for r in 0..BAND_LINES {
            band_k[r].fill(0);
            if cfg.color_mode {
                band_c[r].fill(0);
                band_m[r].fill(0);
                band_y[r].fill(0);
            }
        }

        for r in 0..src_band_rows {
            let y = src_y + r;
            if y >= src_h {
                continue;
            }
            let global_y = y_offset + y;
            let out_row_start = r * render_scale;
            let row_slice = &argb[y * src_w..(y + 1) * src_w];
            let bayer_row = &BAYER_4X4[global_y & 3];

            let reverse = (use_jjn || use_fs) && (global_y & 1) == 1;
            let dir: isize = if reverse { -1 } else { 1 };

            if !cfg.color_mode {
                for step in 0..src_w {
                    let x = if reverse { src_w - 1 - step } else { step };
                    let ex = x + 2;
                    let px = row_slice[x] as u32;
                    let r_val = tone_lut[((px >> 16) & 0xFF) as usize] as i32;
                    let g_val = tone_lut[((px >> 8) & 0xFF) as usize] as i32;
                    let b_val = tone_lut[(px & 0xFF) as usize] as i32;
                    let darkness = (255 - ((77 * r_val + 150 * g_val + 29 * b_val) >> 8)).clamp(0, 255);

                    let dot = if use_jjn {
                        let v = darkness + (err_k0[ex] / 48);
                        let (d, e) = if v >= 128 { (true, v - 255) } else { (false, v) };
                        diffuse_jjn(&mut err_k0, &mut err_k1, &mut err_k2, ex, e, dir);
                        d
                    } else if use_fs {
                        let v = darkness + (err_k0[ex] >> 4);
                        let (d, e) = if v >= 128 { (true, v - 255) } else { (false, v) };
                        diffuse_fs(&mut err_k0, &mut err_k1, ex, e, dir);
                        d
                    } else if cfg.dither_mode == DITHER_ORDERED_BAYER {
                        darkness > bayer_row[x & 3]
                    } else {
                        darkness >= 128
                    };

                    if dot {
                        band_has_data = true;
                        write_1bpp_dot(&mut band_k, out_row_start, render_scale, x);
                    }
                }
            } else {
                for step in 0..src_w {
                    let x = if reverse { src_w - 1 - step } else { step };
                    let ex = x + 2;
                    let px = row_slice[x] as u32;

                    if (px & 0x00FF_FFFF) == 0x00FF_FFFF
                        && tone_lut[255] == 255
                        && (!use_jjn && !use_fs
                            || (err_k0[ex] == 0 && err_c0[ex] == 0 && err_m0[ex] == 0 && err_y0[ex] == 0))
                    {
                        continue;
                    }

                    let r_val = tone_lut[((px >> 16) & 0xFF) as usize];
                    let g_val = tone_lut[((px >> 8) & 0xFF) as usize];
                    let b_val = tone_lut[(px & 0xFF) as usize];

                    let (c_val, m_val, y_val, k_val) =
                        rgb_to_cmyk_clean(r_val, g_val, b_val, cfg.photo_enhance, &gamma_lut);
                    let thresh = if cfg.dither_mode == DITHER_ORDERED_BAYER {
                        bayer_row[x & 3]
                    } else {
                        128
                    };

                    // K (1-bit)
                    let dot_k = if use_jjn {
                        let vk = k_val + (err_k0[ex] / 48);
                        let (d, e) = if vk >= 128 { (true, vk - 255) } else { (false, vk) };
                        diffuse_jjn(&mut err_k0, &mut err_k1, &mut err_k2, ex, e, dir);
                        d
                    } else if use_fs {
                        let vk = k_val + (err_k0[ex] >> 4);
                        let (d, e) = if vk >= 128 { (true, vk - 255) } else { (false, vk) };
                        diffuse_fs(&mut err_k0, &mut err_k1, ex, e, dir);
                        d
                    } else if cfg.dither_mode == DITHER_ORDERED_BAYER {
                        k_val > thresh
                    } else {
                        k_val >= 128
                    };
                    if dot_k {
                        band_has_data = true;
                        write_1bpp_dot(&mut band_k, out_row_start, render_scale, x);
                    }

                    // C (2-bit: 0, 1, 2)
                    let dc: u8 = if use_jjn {
                        let vc = c_val + (err_c0[ex] / 48);
                        let d = if vc >= 170 { 2 } else if vc >= 85 { 1 } else { 0 };
                        let ec = vc - match d { 2 => 255, 1 => 128, _ => 0 };
                        diffuse_jjn(&mut err_c0, &mut err_c1, &mut err_c2, ex, ec, dir);
                        d
                    } else if use_fs {
                        let vc = c_val + (err_c0[ex] >> 4);
                        let d = if vc >= 170 { 2 } else if vc >= 85 { 1 } else { 0 };
                        let ec = vc - match d { 2 => 255, 1 => 128, _ => 0 };
                        diffuse_fs(&mut err_c0, &mut err_c1, ex, ec, dir);
                        d
                    } else if cfg.dither_mode == DITHER_ORDERED_BAYER {
                        if c_val > ((thresh >> 1) + 128) { 2 } else if c_val > (thresh >> 1) { 1 } else { 0 }
                    } else if c_val >= 170 {
                        2
                    } else if c_val >= 85 {
                        1
                    } else {
                        0
                    };
                    if dc > 0 {
                        band_has_data = true;
                        write_2bpp_dot(&mut band_c, out_row_start, render_scale, x, dc);
                    }

                    // M (2-bit: 0, 1, 2)
                    let dm: u8 = if use_jjn {
                        let vm = m_val + (err_m0[ex] / 48);
                        let d = if vm >= 170 { 2 } else if vm >= 85 { 1 } else { 0 };
                        let em = vm - match d { 2 => 255, 1 => 128, _ => 0 };
                        diffuse_jjn(&mut err_m0, &mut err_m1, &mut err_m2, ex, em, dir);
                        d
                    } else if use_fs {
                        let vm = m_val + (err_m0[ex] >> 4);
                        let d = if vm >= 170 { 2 } else if vm >= 85 { 1 } else { 0 };
                        let em = vm - match d { 2 => 255, 1 => 128, _ => 0 };
                        diffuse_fs(&mut err_m0, &mut err_m1, ex, em, dir);
                        d
                    } else if cfg.dither_mode == DITHER_ORDERED_BAYER {
                        if m_val > ((thresh >> 1) + 128) { 2 } else if m_val > (thresh >> 1) { 1 } else { 0 }
                    } else if m_val >= 170 {
                        2
                    } else if m_val >= 85 {
                        1
                    } else {
                        0
                    };
                    if dm > 0 {
                        band_has_data = true;
                        write_2bpp_dot(&mut band_m, out_row_start, render_scale, x, dm);
                    }

                    // Y (1-bit)
                    let dot_y = if use_jjn {
                        let vy = y_val + (err_y0[ex] / 48);
                        let (d, e) = if vy >= 128 { (true, vy - 255) } else { (false, vy) };
                        diffuse_jjn(&mut err_y0, &mut err_y1, &mut err_y2, ex, e, dir);
                        d
                    } else if use_fs {
                        let vy = y_val + (err_y0[ex] >> 4);
                        let (d, e) = if vy >= 128 { (true, vy - 255) } else { (false, vy) };
                        diffuse_fs(&mut err_y0, &mut err_y1, ex, e, dir);
                        d
                    } else if cfg.dither_mode == DITHER_ORDERED_BAYER {
                        y_val > thresh
                    } else {
                        y_val >= 128
                    };
                    if dot_y {
                        band_has_data = true;
                        write_1bpp_dot(&mut band_y, out_row_start, render_scale, x);
                    }
                }
            }

            if use_jjn {
                std::mem::swap(&mut err_k0, &mut err_k1);
                std::mem::swap(&mut err_k1, &mut err_k2);
                err_k2.fill(0);
                if cfg.color_mode {
                    std::mem::swap(&mut err_c0, &mut err_c1);
                    std::mem::swap(&mut err_c1, &mut err_c2);
                    err_c2.fill(0);
                    std::mem::swap(&mut err_m0, &mut err_m1);
                    std::mem::swap(&mut err_m1, &mut err_m2);
                    err_m2.fill(0);
                    std::mem::swap(&mut err_y0, &mut err_y1);
                    std::mem::swap(&mut err_y1, &mut err_y2);
                    err_y2.fill(0);
                }
            } else if use_fs {
                std::mem::swap(&mut err_k0, &mut err_k1);
                err_k1.fill(0);
                if cfg.color_mode {
                    std::mem::swap(&mut err_c0, &mut err_c1);
                    err_c1.fill(0);
                    std::mem::swap(&mut err_m0, &mut err_m1);
                    err_m1.fill(0);
                    std::mem::swap(&mut err_y0, &mut err_y1);
                    err_y1.fill(0);
                }
            }
        }

        if !band_has_data {
            pending_skip_lines += BAND_LINES;
        } else {
            if pending_skip_lines > 0 {
                write_vertical_skip(&mut out, pending_skip_lines);
                pending_skip_lines = 0;
            }
            if cfg.color_mode {
                write_compressed_band(&mut out, &band_c, &mut scratch);
                write_compressed_band(&mut out, &band_m, &mut scratch);
                write_compressed_band(&mut out, &band_y, &mut scratch);
                write_compressed_band(&mut out, &band_k, &mut scratch);
            } else {
                write_compressed_band(&mut out, &band_k, &mut scratch);
            }
        }

        src_y += src_band_rows;
    }

    // Only flush trailing blank bands between stripes; never on the final stripe
    // before Form Feed (0x0C), otherwise Canon G1010 may advance past page bottom and eject a blank sheet.
    if !is_last_stripe && pending_skip_lines > 0 {
        write_vertical_skip(&mut out, pending_skip_lines);
    }

    // Save continuous error state for next stripe
    if let Some(st) = err_state {
        if st.len() >= expected_state_len {
            st[0 * err_len..1 * err_len].copy_from_slice(&err_k0);
            st[1 * err_len..2 * err_len].copy_from_slice(&err_k1);
            st[2 * err_len..3 * err_len].copy_from_slice(&err_k2);
            if cfg.color_mode {
                st[3 * err_len..4 * err_len].copy_from_slice(&err_c0);
                st[4 * err_len..5 * err_len].copy_from_slice(&err_c1);
                st[5 * err_len..6 * err_len].copy_from_slice(&err_c2);
                st[6 * err_len..7 * err_len].copy_from_slice(&err_m0);
                st[7 * err_len..8 * err_len].copy_from_slice(&err_m1);
                st[8 * err_len..9 * err_len].copy_from_slice(&err_m2);
                st[9 * err_len..10 * err_len].copy_from_slice(&err_y0);
                st[10 * err_len..11 * err_len].copy_from_slice(&err_y1);
                st[11 * err_len..12 * err_len].copy_from_slice(&err_y2);
            }
        }
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_clean_ucr_keeps_zero_cyan_on_skin_tones() {
        let gamma = build_gamma_lut();
        // Warm skin tone (R=185, G=135, B=115) -> C must be 0!
        let (c, m, y, k) = rgb_to_cmyk_clean(185, 135, 115, true, &gamma);
        assert_eq!(c, 0);
        assert!(m > 0 && y > 0);
        assert!(k < 80);
    }

    #[test]
    fn test_continuous_stripe_matches_single_pass() {
        let w = 24;
        let h = 16;
        let mut argb = vec![0xFFFF_FFFFu32 as i32; w * h];
        for y in 0..h {
            for x in 0..w {
                let r = ((x * 10) & 0xFF) as u32;
                let g = ((y * 16) & 0xFF) as u32;
                let b = 180u32;
                argb[y * w + x] = (0xFF00_0000 | (r << 16) | (g << 8) | b) as i32;
            }
        }
        let cfg = CanonEncodeConfig {
            printer_width_px: 4800,
            render_scale: 2,
            color_mode: true,
            dither_mode: DITHER_FLOYD_STEINBERG,
            brightness: 0,
            darkness: 0,
            contrast: 0,
            photo_enhance: true,
        };
        let full = encode_canon_raster_bands(&argb, w, h, 0, true, cfg, None);
        let mut err_state = vec![0i32; 12 * (w + 4)];
        let mut part1 = encode_canon_raster_bands(&argb[..w * 8], w, 8, 0, false, cfg, Some(&mut err_state));
        let part2 = encode_canon_raster_bands(&argb[w * 8..], w, 8, 8, true, cfg, Some(&mut err_state));
        part1.extend_from_slice(&part2);
        assert_eq!(full, part1);
    }
}
