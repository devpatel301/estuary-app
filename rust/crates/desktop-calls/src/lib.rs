//! Calls on the desktop: Matrix calls through LiveKit's Rust SDK, and the media (audio devices,
//! echo cancellation, codecs, capture) both networks' calls use, from LiveKit's WebRTC build.

mod device_audio;
mod encoded_video;
mod h264;
mod matrix;
mod video;

pub use device_audio::{AudioOutput, DeviceAudio, DeviceAudioStats, RATE as DEVICE_AUDIO_RATE};
pub use encoded_video::{EncodedVideo, SendPicture};
pub use h264::{Encoded, H264Decoder, H264Encoder};
pub use matrix::{IceServer, MatrixMedia, MatrixMediaConfig, MediaEvent, RemoteState};
pub use video::{CameraCapture, OWN as OWN_PICTURE, Picture, Pictures, ScreenCapture, ShareSource};

#[cfg(test)]
mod tests {
    /// The prebuilt WebRTC links and starts: its peer connection factory comes up.
    #[test]
    fn webrtc_starts() {
        let factory = livekit::webrtc::peer_connection_factory::PeerConnectionFactory::default();
        drop(factory);
    }
}
