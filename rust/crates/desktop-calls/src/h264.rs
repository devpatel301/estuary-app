//! H.264 for desktop WhatsApp video calls, through the codecs LiveKit's prebuilt WebRTC already
//! links (OpenH264's encoder, FFmpeg's decoder): `h264_encoder.cpp` and `h264_decoder.c` are thin
//! shims compiled against the prebuilt's own headers (see build.rs), so no second codec library is
//! linked in.

use std::{
    ffi::{c_int, c_void},
    ptr::NonNull,
};

use livekit::webrtc::prelude::{I420Buffer, VideoBuffer};

#[repr(C)]
struct RawEncoder {
    _private: [u8; 0],
}

#[repr(C)]
struct RawDecoder {
    _private: [u8; 0],
}

type OnPicture = extern "C" fn(
    user: *mut c_void,
    y: *const u8,
    stride_y: c_int,
    u: *const u8,
    stride_u: c_int,
    v: *const u8,
    stride_v: c_int,
    width: c_int,
    height: c_int,
);

unsafe extern "C" {
    fn est_h264_encoder_new(
        width: c_int,
        height: c_int,
        fps: f32,
        bitrate: c_int,
        keyframe_interval: c_int,
        screen: c_int,
    ) -> *mut RawEncoder;
    fn est_h264_encode(
        e: *mut RawEncoder,
        y: *const u8,
        stride_y: c_int,
        u: *const u8,
        stride_u: c_int,
        v: *const u8,
        stride_v: c_int,
        time_ms: i64,
        keyframe: c_int,
        out: *mut *const u8,
        out_len: *mut usize,
        is_keyframe: *mut c_int,
    ) -> c_int;
    fn est_h264_encoder_free(e: *mut RawEncoder);
    fn est_h264_decoder_new() -> *mut RawDecoder;
    fn est_h264_decode(
        d: *mut RawDecoder,
        data: *const u8,
        len: usize,
        on_picture: OnPicture,
        user: *mut c_void,
    ) -> c_int;
    fn est_h264_decoder_free(d: *mut RawDecoder);
}

/// One encoded picture: an Annex-B access unit.
pub struct Encoded {
    pub data: Vec<u8>,
    pub keyframe: bool,
}

/// An H.264 encoder for pictures of one size.
pub struct H264Encoder {
    raw: NonNull<RawEncoder>,
    width: u32,
    height: u32,
}

// The encoder is used from one thread at a time (it's behind `&mut`).
unsafe impl Send for H264Encoder {}

impl H264Encoder {
    /// `bitrate` in bits a second; a keyframe every `keyframe_interval` pictures (0: only the
    /// first, and when asked). `screen`: tuned for a shared screen.
    pub fn new(
        width: u32,
        height: u32,
        fps: f32,
        bitrate: u32,
        keyframe_interval: u32,
        screen: bool,
    ) -> Option<Self> {
        // SAFETY: plain values in; a null pointer means it failed.
        let raw = unsafe {
            est_h264_encoder_new(
                width as c_int,
                height as c_int,
                fps,
                bitrate as c_int,
                keyframe_interval as c_int,
                c_int::from(screen),
            )
        };
        NonNull::new(raw).map(|raw| Self { raw, width, height })
    }

    pub fn size(&self) -> (u32, u32) {
        (self.width, self.height)
    }

    /// Encodes `picture` (of the encoder's size); `None` when it failed or was skipped.
    pub fn encode(
        &mut self,
        picture: &I420Buffer,
        time_ms: i64,
        keyframe: bool,
    ) -> Option<Encoded> {
        if picture.width() != self.width || picture.height() != self.height {
            return None;
        }
        let (stride_y, stride_u, stride_v) = picture.strides();
        let (y, u, v) = picture.data();
        let (mut out, mut out_len, mut is_keyframe) = (std::ptr::null(), 0usize, 0);
        // SAFETY: the planes outlive the call and match the encoder's size (checked above); the
        // output stays valid until the next call on this encoder, and is copied before that.
        let done = unsafe {
            est_h264_encode(
                self.raw.as_ptr(),
                y.as_ptr(),
                stride_y as c_int,
                u.as_ptr(),
                stride_u as c_int,
                v.as_ptr(),
                stride_v as c_int,
                time_ms,
                c_int::from(keyframe),
                &mut out,
                &mut out_len,
                &mut is_keyframe,
            )
        };
        if done != 0 || out.is_null() || out_len == 0 {
            return None;
        }
        // SAFETY: `out` holds `out_len` bytes (see above).
        let data = unsafe { std::slice::from_raw_parts(out, out_len) }.to_vec();
        Some(Encoded {
            data,
            keyframe: is_keyframe != 0,
        })
    }
}

impl Drop for H264Encoder {
    fn drop(&mut self) {
        // SAFETY: made by est_h264_encoder_new, freed once.
        unsafe { est_h264_encoder_free(self.raw.as_ptr()) }
    }
}

/// An H.264 decoder: access units in, I420 pictures out.
pub struct H264Decoder {
    raw: NonNull<RawDecoder>,
}

// Used from one thread at a time (behind `&mut`).
unsafe impl Send for H264Decoder {}

impl H264Decoder {
    pub fn new() -> Option<Self> {
        // SAFETY: no arguments; a null pointer means it failed.
        NonNull::new(unsafe { est_h264_decoder_new() }).map(|raw| Self { raw })
    }

    /// Decodes one Annex-B access unit: the pictures it completed (usually one; none while the
    /// decoder waits for a keyframe), or `None` when it couldn't be decoded.
    pub fn decode(&mut self, access_unit: &[u8]) -> Option<Vec<I420Buffer>> {
        let mut pictures: Vec<I420Buffer> = Vec::new();
        // SAFETY: the data outlives the call; the callback only runs during it, with `user`
        // pointing at `pictures`.
        let decoded = unsafe {
            est_h264_decode(
                self.raw.as_ptr(),
                access_unit.as_ptr(),
                access_unit.len(),
                take_picture,
                (&mut pictures as *mut Vec<I420Buffer>).cast(),
            )
        };
        (decoded >= 0).then_some(pictures)
    }
}

impl Drop for H264Decoder {
    fn drop(&mut self) {
        // SAFETY: made by est_h264_decoder_new, freed once.
        unsafe { est_h264_decoder_free(self.raw.as_ptr()) }
    }
}

/// Copies a decoded picture's planes into an [`I420Buffer`] of its own.
extern "C" fn take_picture(
    user: *mut c_void,
    y: *const u8,
    stride_y: c_int,
    u: *const u8,
    stride_u: c_int,
    v: *const u8,
    stride_v: c_int,
    width: c_int,
    height: c_int,
) {
    if width <= 0 || height <= 0 || stride_y < width || y.is_null() || u.is_null() || v.is_null() {
        return;
    }
    // SAFETY: `user` is the Vec handed to est_h264_decode, alive for this call.
    let pictures = unsafe { &mut *user.cast::<Vec<I420Buffer>>() };
    let (w, h) = (width as usize, height as usize);
    let (cw, ch) = (w.div_ceil(2), h.div_ceil(2));
    let mut picture = I420Buffer::new(width as u32, height as u32);
    let (dsy, dsu, dsv) = picture.strides();
    let (dy, du, dv) = picture.data_mut();
    // SAFETY: FFmpeg's planes hold `height` rows of `stride` bytes (half-height for colour), at
    // least `width` (half-width) of them pixels; the destination planes are the same size.
    unsafe {
        copy_plane(y, stride_y as usize, dy, dsy as usize, w, h);
        copy_plane(u, stride_u as usize, du, dsu as usize, cw, ch);
        copy_plane(v, stride_v as usize, dv, dsv as usize, cw, ch);
    }
    pictures.push(picture);
}

/// # Safety
/// `src` holds `rows` rows of `src_stride` bytes, each with at least `width` readable.
unsafe fn copy_plane(
    src: *const u8,
    src_stride: usize,
    dst: &mut [u8],
    dst_stride: usize,
    width: usize,
    rows: usize,
) {
    for row in 0..rows {
        // SAFETY: see the function's contract.
        let line = unsafe { std::slice::from_raw_parts(src.add(row * src_stride), width) };
        dst[row * dst_stride..][..width].copy_from_slice(line);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A picture survives encoding and decoding: the first is a keyframe, it decodes to the same
    /// size, and its grey comes back grey.
    #[test]
    fn encodes_and_decodes() {
        let (w, h) = (320, 240);
        let mut picture = I420Buffer::new(w, h);
        {
            let (y, u, v) = picture.data_mut();
            y.fill(128);
            u.fill(128);
            v.fill(128);
        }
        let mut encoder = H264Encoder::new(w, h, 15.0, 300_000, 0, false).expect("an encoder");
        let mut decoder = H264Decoder::new().expect("a decoder");
        let first = encoder.encode(&picture, 0, true).expect("encoded");
        assert!(first.keyframe, "the first picture is a keyframe");
        assert_eq!(&first.data[..4], &[0, 0, 0, 1], "Annex-B start code");
        let mut decoded = decoder.decode(&first.data).expect("decodes");
        // A decoder may hold a picture back until the next one comes.
        if decoded.is_empty() {
            let next = encoder.encode(&picture, 66, false).expect("encoded");
            decoded = decoder.decode(&next.data).expect("decodes");
        }
        let out = decoded.first().expect("a picture");
        assert_eq!((out.width(), out.height()), (w, h));
        let (y, _, _) = out.data();
        assert!(
            (i32::from(y[w as usize * 120 + 160]) - 128).abs() < 8,
            "grey stays grey"
        );
    }
}
