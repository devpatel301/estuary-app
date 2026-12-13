/* H.264 decoding for desktop WhatsApp video calls, with the FFmpeg that LiveKit's prebuilt WebRTC
 * already carries (its H.264 decoder; no second copy linked in). Takes Annex-B access units and
 * hands each decoded picture's I420 planes to a callback. See h264.rs. */

#include <stdint.h>
#include <stdlib.h>
#include <string.h>

/* LiveKit's Linux builds carry FFmpeg with every symbol renamed LK_<name> (see build.rs): the
 * names this file calls, renamed before the headers declare them. */
#ifdef EST_FFMPEG_LK_PREFIX
#define av_frame_alloc LK_av_frame_alloc
#define av_frame_free LK_av_frame_free
#define av_frame_unref LK_av_frame_unref
#define av_packet_alloc LK_av_packet_alloc
#define av_packet_free LK_av_packet_free
#define avcodec_alloc_context3 LK_avcodec_alloc_context3
#define avcodec_find_decoder LK_avcodec_find_decoder
#define avcodec_free_context LK_avcodec_free_context
#define avcodec_open2 LK_avcodec_open2
#define avcodec_receive_frame LK_avcodec_receive_frame
#define avcodec_send_packet LK_avcodec_send_packet
#endif

#include "libavcodec/avcodec.h"
#include "libavutil/frame.h"

typedef struct EstH264Decoder {
  AVCodecContext *ctx;
  AVPacket *packet;
  AVFrame *frame;
  uint8_t *buffer;
  size_t capacity;
} EstH264Decoder;

typedef void (*EstPicture)(void *user, const uint8_t *y, int stride_y, const uint8_t *u,
                           int stride_u, const uint8_t *v, int stride_v, int width, int height);

void est_h264_decoder_free(EstH264Decoder *d) {
  if (d == NULL) return;
  avcodec_free_context(&d->ctx);
  av_packet_free(&d->packet);
  av_frame_free(&d->frame);
  free(d->buffer);
  free(d);
}

EstH264Decoder *est_h264_decoder_new(void) {
  const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_H264);
  if (codec == NULL) return NULL;
  EstH264Decoder *d = calloc(1, sizeof *d);
  if (d == NULL) return NULL;
  d->ctx = avcodec_alloc_context3(codec);
  d->packet = av_packet_alloc();
  d->frame = av_frame_alloc();
  if (d->ctx == NULL || d->packet == NULL || d->frame == NULL) {
    est_h264_decoder_free(d);
    return NULL;
  }
  d->ctx->thread_count = 1;
  if (avcodec_open2(d->ctx, codec, NULL) < 0) {
    est_h264_decoder_free(d);
    return NULL;
  }
  return d;
}

/* Decodes one access unit: the number of pictures handed to `on_picture`, or a negative error. */
int est_h264_decode(EstH264Decoder *d, const uint8_t *data, size_t len, EstPicture on_picture,
                    void *user) {
  size_t need = len + AV_INPUT_BUFFER_PADDING_SIZE;
  if (d->capacity < need) {
    uint8_t *grown = realloc(d->buffer, need);
    if (grown == NULL) return -1;
    d->buffer = grown;
    d->capacity = need;
  }
  memcpy(d->buffer, data, len);
  memset(d->buffer + len, 0, AV_INPUT_BUFFER_PADDING_SIZE);
  d->packet->data = d->buffer;
  d->packet->size = (int)len;
  int sent = avcodec_send_packet(d->ctx, d->packet);
  d->packet->data = NULL;
  d->packet->size = 0;
  if (sent < 0 && sent != AVERROR(EAGAIN)) return sent;
  int pictures = 0;
  while (avcodec_receive_frame(d->ctx, d->frame) == 0) {
    AVFrame *f = d->frame;
    if (f->format == AV_PIX_FMT_YUV420P || f->format == AV_PIX_FMT_YUVJ420P) {
      on_picture(user, f->data[0], f->linesize[0], f->data[1], f->linesize[1], f->data[2],
                 f->linesize[2], f->width, f->height);
      pictures++;
    }
    av_frame_unref(f);
  }
  return pictures;
}
