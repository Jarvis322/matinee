// Decodes AirPlay's ALAC music frames to 16-bit stereo PCM, because Android has no ALAC decoder of its own.
#include <android/log.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#include <vector>

#include "ALACBitUtilities.h"
#include "ALACDecoder.h"

namespace {

// 44.1 kHz, 16-bit, stereo, 352 samples per frame: the format AirPlay announces for ALAC.
const uint8_t kMagicCookie[] = {0x00, 0x00, 0x00, 0x24, 0x61, 0x6c, 0x61, 0x63, 0x00, 0x00, 0x00, 0x00,
                                0x00, 0x00, 0x01, 0x60, 0x00, 0x10, 0x28, 0x0a, 0x0e, 0x02, 0x00, 0xff,
                                0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xac, 0x44};
const uint32_t kSamplesPerFrame = 352;
const uint32_t kChannels = 2;
// Beyond the frame's own length: the few bytes a single 32-bit read reaches past its starting byte.
const size_t kReadSlack = 16;

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_tcltv_sahne_airplay_AlacDecoder_create(JNIEnv *, jobject) {
    auto *decoder = new ALACDecoder();
    if (decoder->Init(const_cast<uint8_t *>(kMagicCookie), sizeof(kMagicCookie)) != 0) {
        delete decoder;
        return 0;
    }
    // decode() sizes its output for this format; a config read in the wrong byte order would overrun it.
    if (decoder->mConfig.frameLength != kSamplesPerFrame || decoder->mConfig.numChannels != kChannels) {
        __android_log_print(ANDROID_LOG_ERROR, "MatineeAirPlay", "ALAC config misread: %u samples, %u channels",
                            decoder->mConfig.frameLength, decoder->mConfig.numChannels);
        delete decoder;
        return 0;
    }
    return reinterpret_cast<jlong>(decoder);
}

/** Returns the decoded 16-bit PCM bytes, or null when the frame is damaged. */
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_tcltv_sahne_airplay_AlacDecoder_decode(JNIEnv *env, jobject, jlong handle, jbyteArray frame) {
    auto *decoder = reinterpret_cast<ALACDecoder *>(handle);
    if (!decoder) return nullptr;
    jsize length = env->GetArrayLength(frame);
    // dyn_decomp bounds its reads by the whole frame's size but counts from the current position, so a damaged frame
    // can send it up to a frame's length past the end (a SIGSEGV seen in Play vitals). The zeroed tail keeps those
    // reads inside memory we own; the decoded result of such a frame is noise, so it is dropped below.
    std::vector<uint8_t> input(static_cast<size_t>(length) * 2 + kReadSlack, 0);
    env->GetByteArrayRegion(frame, 0, length, reinterpret_cast<jbyte *>(input.data()));
    BitBuffer bits;
    BitBufferInit(&bits, input.data(), static_cast<uint32_t>(length));
    uint8_t pcm[kSamplesPerFrame * kChannels * 2];
    uint32_t samples = 0;
    int32_t status = decoder->Decode(&bits, pcm, kSamplesPerFrame, kChannels, &samples);
    if (bits.cur > bits.end) return nullptr;
    if (status != 0 || samples == 0) return nullptr;
    jsize bytes = static_cast<jsize>(samples * kChannels * 2);
    jbyteArray output = env->NewByteArray(bytes);
    env->SetByteArrayRegion(output, 0, bytes, reinterpret_cast<jbyte *>(pcm));
    return output;
}

extern "C" JNIEXPORT void JNICALL
Java_com_tcltv_sahne_airplay_AlacDecoder_destroy(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<ALACDecoder *>(handle);
}
