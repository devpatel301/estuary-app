// H.264 encoding for desktop WhatsApp video calls, with the OpenH264 that LiveKit's prebuilt WebRTC
// already carries (no second copy linked in): Constrained Baseline, one slice, Annex-B access units
// with SPS and PPS before each keyframe, as WhatsApp's apps send them. See h264.rs.

#include <cstdint>
#include <cstring>
#include <vector>

#include "codec_api.h"

struct EstH264Encoder {
  ISVCEncoder* encoder = nullptr;
  int width = 0;
  int height = 0;
  std::vector<uint8_t> out;
};

extern "C" void est_h264_encoder_free(EstH264Encoder* e) {
  if (e == nullptr) return;
  if (e->encoder != nullptr) {
    e->encoder->Uninitialize();
    WelsDestroySVCEncoder(e->encoder);
  }
  delete e;
}

// `screen`: tuned for a shared screen (sharp text, few changes) rather than a camera.
extern "C" EstH264Encoder* est_h264_encoder_new(int width, int height, float fps, int bitrate,
                                                int keyframe_interval, int screen) {
  ISVCEncoder* encoder = nullptr;
  if (WelsCreateSVCEncoder(&encoder) != 0 || encoder == nullptr) return nullptr;
  auto* e = new EstH264Encoder();
  e->encoder = encoder;
  e->width = width;
  e->height = height;

  SEncParamExt p;
  std::memset(&p, 0, sizeof p);
  encoder->GetDefaultParams(&p);
  p.iUsageType = screen ? SCREEN_CONTENT_REAL_TIME : CAMERA_VIDEO_REAL_TIME;
  p.iPicWidth = width;
  p.iPicHeight = height;
  p.iTargetBitrate = bitrate;
  p.iMaxBitrate = bitrate + bitrate / 2;
  p.iRCMode = RC_BITRATE_MODE;
  p.fMaxFrameRate = fps;
  p.bEnableFrameSkip = true;
  p.uiIntraPeriod = static_cast<unsigned int>(keyframe_interval);
  p.eSpsPpsIdStrategy = CONSTANT_ID;
  p.bPrefixNalAddingCtrl = false;
  p.iComplexityMode = LOW_COMPLEXITY;
  p.iMultipleThreadIdc = 1;
  p.iSpatialLayerNum = 1;
  p.iTemporalLayerNum = 1;
  p.bEnableDenoise = false;
  p.bEnableBackgroundDetection = true;
  p.bEnableAdaptiveQuant = true;
  p.bEnableLongTermReference = false;
  SSpatialLayerConfig& layer = p.sSpatialLayers[0];
  layer.iVideoWidth = width;
  layer.iVideoHeight = height;
  layer.fFrameRate = fps;
  layer.iSpatialBitrate = bitrate;
  layer.iMaxSpatialBitrate = p.iMaxBitrate;
  layer.uiProfileIdc = PRO_BASELINE;
  layer.sSliceArgument.uiSliceMode = SM_SINGLE_SLICE;
  if (encoder->InitializeExt(&p) != 0) {
    est_h264_encoder_free(e);
    return nullptr;
  }
  int format = videoFormatI420;
  encoder->SetOption(ENCODER_OPTION_DATAFORMAT, &format);
  return e;
}

// Encodes one I420 picture of the encoder's size. On success `*out` points at the access unit
// (empty when the encoder skipped the picture), valid until the next call.
extern "C" int est_h264_encode(EstH264Encoder* e, const uint8_t* y, int stride_y, const uint8_t* u,
                               int stride_u, const uint8_t* v, int stride_v, int64_t time_ms,
                               int keyframe, const uint8_t** out, size_t* out_len,
                               int* is_keyframe) {
  if (keyframe) e->encoder->ForceIntraFrame(true);
  SSourcePicture picture;
  std::memset(&picture, 0, sizeof picture);
  picture.iColorFormat = videoFormatI420;
  picture.iPicWidth = e->width;
  picture.iPicHeight = e->height;
  picture.iStride[0] = stride_y;
  picture.iStride[1] = stride_u;
  picture.iStride[2] = stride_v;
  picture.pData[0] = const_cast<uint8_t*>(y);
  picture.pData[1] = const_cast<uint8_t*>(u);
  picture.pData[2] = const_cast<uint8_t*>(v);
  picture.uiTimeStamp = time_ms;
  SFrameBSInfo info;
  std::memset(&info, 0, sizeof info);
  if (e->encoder->EncodeFrame(&picture, &info) != cmResultSuccess) return -1;
  e->out.clear();
  if (info.eFrameType != videoFrameTypeSkip && info.eFrameType != videoFrameTypeInvalid) {
    for (int i = 0; i < info.iLayerNum; ++i) {
      const SLayerBSInfo& layer = info.sLayerInfo[i];
      int size = 0;
      for (int n = 0; n < layer.iNalCount; ++n) size += layer.pNalLengthInByte[n];
      e->out.insert(e->out.end(), layer.pBsBuf, layer.pBsBuf + size);
    }
  }
  *out = e->out.data();
  *out_len = e->out.size();
  *is_keyframe = info.eFrameType == videoFrameTypeIDR ? 1 : 0;
  return 0;
}
