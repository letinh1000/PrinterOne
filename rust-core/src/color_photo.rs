//! High-quality color photo printing pipeline & Canon PIXMA G1010 IJ Raster encoder.
//!
//! Features:
//! - Tone LUT (brightness, darkness, contrast)
//! - Perceptual vibrance + shadow lift for plain/photo inkjet paper
//! - Smooth GCR (Gray Component Replacement) + UCR (Under Color Removal) to keep skin tones
//!   and pastels clean while producing crisp deep blacks without over-wetting paper
//! - Serpentine Jarvis-Judice-Ninke (JJN, 12-neighbor) & Serpentine Floyd-Steinberg dithering
//! - Native 1-bpp (K, Y) and 2-bpp (C, M) dot packing + PackBits RLE + ESC(e / ESC(F framing

const BAND_LINES: usize = 8;

const BAYER_4X4: [[i32; 4]; 4] = [
    [15, 135, 45, 165],
    [195, 75, 225, 105],
    [60, 180, 30, 150],
    [240, 120, 210, 90],
];

/// Dithering modes matching PrintOptions.java
pub const DITHER_FLOYD_STEINBERG: i32 = 0;
pub const DITHER_ORDERED_BAYER: i32 = 1;
pub const DITHER_THRESHOLD: i32 = 2;
/// New high-quality 12-neighbor photographic dithering (Jarvis-Judice-Ninke)
pub const DITHER_PHOTO_JJN: i32 = 3;

#[derive(Clone, Copy, Debug)]
pub struct CanonEncodeConfig {
    pub printer_width_px: usize,
    pub render_scale: usize, // 2 (300 DPI) or 4 (150 DPI)
    pub color_mode: bool,
    pub dither_mode: i32,
    pub brightness: i32, // -40..+40
    pub darkness: i32,   // -50..+50
    pub contrast: i32,   // -50..+50
    pub photo_enhance: bool,
}

/// Builds a 256-entry Tone LUT combining contrast, darkness, and brightness.
pub fn build_tone_lut(brightness: i32, darkness: i32, contrast: i32) -> [u8; 256] {
    let mut lut = [0u8; 256];
    let c_factor = 1.0 + (contrast.clamp(-50, 50) as f32) / 50.0;
    let d_shift = (darkness.clamp(-50, 50) as f32) * 1.4; // positive darkness = darker output
    let b_shift = (brightness.clamp(-40, 40) as f32) * 2.55; // positive brightness = brighter output

    for i in 0..256 {
        let mut v = (i as f32 - 128.0) * c_factor + 128.0 - d_shift + b_shift;
        if v < 0.0 {
            v = 0.0;
        } else if v > 255.0 {
            v = 255.0;
        }
        lut[i] = v.round() as u8;
    }
    lut
}

/// Applies subtle perceptual vibrance and shadow lift tailored for color inkjet printing.
/// Preserves skin tones (warm red-yellow hue) while preventing muddy shadows on plain paper.
#[inline]
fn enhance_photo_rgb(r: u8, g: u8, b: u8) -> (u8, u8, u8) {
    let rf = r as f32 / 255.0;
    let gf = g as f32 / 255.0;
    let bf = b as f32 / 255.0;

    // 1. Subtle gamma lift in shadows (inkjet dot gain darkens midtones/shadows)
    let rl = rf.powf(0.92);
    let gl = gf.powf(0.92);
    let bl = bf.powf(0.92);

    // 2. Adaptive vibrance: boosts muted colors slightly, protects already-saturated & skin hues
    let max_c = rl.max(gl).max(bl);
    let min_c = rl.min(gl).min(bl);
    let sat = max_c - min_c;
    let avg = (rl + gl + bl) * (1.0 / 3.0);

    // Detect warm skin-tone region (R > G > B) and dampen boost there
    let is_skin = rl > gl && gl > bl && (rl - bl) > 0.08;
    let strength = if is_skin { 0.06 } else { 0.16 };
    let boost = (1.0 - sat) * strength;

    let ro = (rl + (rl - avg) * boost).clamp(0.0, 1.0);
    let go = (gl + (gl - avg) * boost).clamp(0.0, 1.0);
    let bo = (bl + (bl - avg) * boost).clamp(0.0, 1.0);

    (
        (ro * 255.0).round() as u8,
        (go * 255.0).round() as u8,
        (bo * 255.0).round() as u8,
    )
}

/// Smooth GCR/UCR RGB -> CMYK conversion (0..255 per channel).
/// Keeps black dots out of light skin tones and pastels (GCR starts smoothly above neutral 52),
/// while replacing heavy neutral CMY in shadows with clean K ink to prevent paper soaking.
#[inline]
fn rgb_to_cmyk_smooth_gcr(r: u8, g: u8, b: u8, photo_enhance: bool) -> (i32, i32, i32, i32) {
    let (re, ge, be) = if photo_enhance {
        enhance_photo_rgb(r, g, b)
    } else {
        (r, g, b)
    };

    let c_raw = 255 - re as i32;
    let m_raw = 255 - ge as i32;
    let y_raw = 255 - be as i32;
    let min_cmy = c_raw.min(m_raw).min(y_raw);

    if min_cmy >= 252 {
        return (0, 0, 0, 255);
    }

    if !photo_enhance {
        // Classic fast UCR
        if min_cmy == 0 {
            return (c_raw, m_raw, y_raw, 0);
        }
        let denom = 255 - min_cmy;
        let c = ((c_raw - min_cmy) * 255) / denom;
        let m = ((m_raw - min_cmy) * 255) / denom;
        let y = ((y_raw - min_cmy) * 255) / denom;
        return (c, m, y, min_cmy);
    }

    // Smooth GCR curve: K starts softly at neutral >= 48 so highlights & skin stay silky smooth
    const GCR_START: i32 = 48;
    let k = if min_cmy <= GCR_START {
        0
    } else {
        let t = (min_cmy - GCR_START) as f32 / (255.0 - GCR_START as f32);
        // Smooth quadratic ramp to 0.90 max K, keeping slight CMY undercolor for rich photo black
        (t * t * 235.0).round() as i32
    };

    let ucr = (k * 85) / 100;
    let c = (c_raw - ucr).clamp(0, 255);
    let m = (m_raw - ucr).clamp(0, 255);
    let y = (y_raw - ucr).clamp(0, 255);

    (c, m, y, k.clamp(0, 255))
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

/// Fast native PackBits RLE compression.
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

/// Diffuse error for 12-neighbor Jarvis-Judice-Ninke (divisor 48) in serpentine direction.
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

/// Diffuse error for 4-neighbor Floyd-Steinberg (divisor 16) in serpentine direction.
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

/// Encodes a full page (or stripe whose height is a multiple of BAND_LINES/render_scale)
/// of ARGB pixels into Canon PIXMA G1010 IJ Raster band commands (`ESC ( e` and `ESC ( F`).
pub fn encode_canon_raster_bands(
    argb: &[i32],
    src_w: usize,
    src_h: usize,
    cfg: CanonEncodeConfig,
) -> Vec<u8> {
    if src_w == 0 || src_h == 0 || argb.len() < src_w * src_h {
        return Vec::new();
    }

    let render_scale = if cfg.render_scale == 4 { 4 } else { 2 };
    let src_band_rows = BAND_LINES / render_scale; // 4 for scale 2, 2 for scale 4
    let bytes_1bpp = cfg.printer_width_px / 8;
    let bytes_2bpp = cfg.printer_width_px / 4;

    let tone_lut = build_tone_lut(cfg.brightness, cfg.darkness, cfg.contrast);
    let use_jjn = cfg.dither_mode == DITHER_PHOTO_JJN
        || (cfg.color_mode && cfg.photo_enhance && cfg.dither_mode == DITHER_FLOYD_STEINBERG);
    let use_fs = !use_jjn && cfg.dither_mode == DITHER_FLOYD_STEINBERG;

    let mut band_k = vec![vec![0u8; bytes_1bpp]; BAND_LINES];
    let mut band_c = if cfg.color_mode {
        vec![vec![0u8; bytes_2bpp]; BAND_LINES]
    } else {
        Vec::new()
    };
    let mut band_m = if cfg.color_mode {
        vec![vec![0u8; bytes_2bpp]; BAND_LINES]
    } else {
        Vec::new()
    };
    let mut band_y = if cfg.color_mode {
        vec![vec![0u8; bytes_1bpp]; BAND_LINES]
    } else {
        Vec::new()
    };

    // Error buffers padded by 2 on both sides for JJN 2-pixel reach
    let err_len = src_w + 4;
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
            let out_row_start = r * render_scale;
            let row_slice = &argb[y * src_w..(y + 1) * src_w];
            let bayer_row = &BAYER_4X4[y & 3];

            // Serpentine scan: alternate left-to-right and right-to-left on odd rows
            let reverse = (use_jjn || use_fs) && (y & 1) == 1;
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

                    // Fast white-pixel skip when no error is carried in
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
                        rgb_to_cmyk_smooth_gcr(r_val, g_val, b_val, cfg.photo_enhance);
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

            // Rotate error rows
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

    // Flush any trailing blank bands so multi-stripe encoding preserves exact vertical alignment
    if pending_skip_lines > 0 {
        write_vertical_skip(&mut out, pending_skip_lines);
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_smooth_gcr_keeps_skin_tones_clean_of_black() {
        // Warm skin tone (R=235, G=190, B=165) -> min_cmy is small, K should be 0
        let (c, m, y, k) = rgb_to_cmyk_smooth_gcr(235, 190, 165, true);
        assert_eq!(k, 0);
        assert!(m > 0 && y > 0);
        assert!(c < m);
    }

    #[test]
    fn test_packbits_and_color_photo_band_encoding() {
        let w = 32;
        let h = 8;
        let mut argb = vec![0xFFFF_FFFFu32 as i32; w * h];
        // Draw a colorful gradient patch
        for y in 0..h {
            for x in 0..w {
                let r = ((x * 8) & 0xFF) as u32;
                let g = ((y * 32) & 0xFF) as u32;
                let b = 200u32;
                argb[y * w + x] = (0xFF00_0000 | (r << 16) | (g << 8) | b) as i32;
            }
        }
        let cfg = CanonEncodeConfig {
            printer_width_px: 4800,
            render_scale: 2,
            color_mode: true,
            dither_mode: DITHER_PHOTO_JJN,
            brightness: 0,
            darkness: 0,
            contrast: 10,
            photo_enhance: true,
        };
        let encoded = encode_canon_raster_bands(&argb, w, h, cfg);
        assert!(!encoded.is_empty());
        // Must start with ESC ( F
        assert_eq!(&encoded[0..3], &[0x1B, b'(', b'F']);
    }
}
