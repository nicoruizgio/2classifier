#include <dlfcn.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef __linux__
#include <sched.h>
#endif

#include "decision.h"
#include "ggml-backend.h"
#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_TAG "LlamaClassifierJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) std::fprintf(stdout, __VA_ARGS__)
#define LOGE(...) std::fprintf(stderr, __VA_ARGS__)
#endif

namespace {

constexpr int32_t kBatchSize = 512;

std::mutex g_backend_mutex;
bool g_backend_ready = false;

// Path of the loaded library that contains `address`, or empty when unknown.
std::string library_path_of(const void *address) {
    Dl_info info;
    if (dladdr(address, &info) == 0 || info.dli_fname == nullptr) {
        return {};
    }
    return info.dli_fname;
}

// Loads the CPU backend that fits this CPU best from the directory this library is in, which
// on Android is the app's native library directory. False when there is none that can run.
bool ensure_backend_initialized() {
    const std::lock_guard<std::mutex> lock(g_backend_mutex);
    if (g_backend_ready) {
        return true;
    }

    const std::string library = library_path_of(&g_backend_mutex);
    const std::string directory = library.substr(0, library.find_last_of('/') + 1);
    // A static build for a development computer has its CPU backend already.
    if (ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU) == nullptr && !directory.empty()) {
        ggml_backend_load_all_from_path(directory.c_str());
    }
    ggml_backend_dev_t cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (cpu == nullptr) {
        LOGE("No CPU backend could be loaded from '%s'.", directory.c_str());
        return false;
    }

    llama_backend_init();
    LOGI("CPU backend: %s", library_path_of(ggml_backend_dev_backend_reg(cpu)).c_str());
    g_backend_ready = true;
    return true;
}

struct LlamaSession {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    int32_t n_ctx = 2048;
    std::vector<llama_token> cached_prefix_tokens;
    int32_t last_reused_prefix_tokens = 0;
    std::string last_error;
    // Set from another thread to stop a running nativeGenerate or nativeDecide.
    std::atomic<bool> abort_requested{false};
};

bool is_abort_requested(void *data) {
    return static_cast<LlamaSession *>(data)->abort_requested.load(std::memory_order_relaxed);
}

std::string jstring_to_utf8(JNIEnv *env, jstring jstr) {
    if (jstr == nullptr) {
        return {};
    }
    const char *chars = env->GetStringUTFChars(jstr, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return result;
}

std::string bytes_to_string(JNIEnv *env, jbyteArray bytes) {
    std::string result(static_cast<size_t>(env->GetArrayLength(bytes)), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(result.size()), reinterpret_cast<jbyte *>(result.data()));
    return result;
}

std::vector<llama_token> tokenize_text(
    const llama_vocab *vocab,
    const std::string &text,
    bool add_special
) {
    if (text.empty()) {
        return {};
    }
    const int32_t n_prompt = -llama_tokenize(
        vocab,
        text.c_str(),
        static_cast<int32_t>(text.size()),
        nullptr,
        0,
        add_special,
        /* parse_special = */ true
    );
    if (n_prompt <= 0) {
        return {};
    }
    std::vector<llama_token> tokens(static_cast<size_t>(n_prompt));
    const int32_t actual = llama_tokenize(
        vocab,
        text.c_str(),
        static_cast<int32_t>(text.size()),
        tokens.data(),
        static_cast<int32_t>(tokens.size()),
        add_special,
        /* parse_special = */ true
    );
    if (actual < 0) {
        return {};
    }
    tokens.resize(static_cast<size_t>(actual));
    return tokens;
}

bool decode_token_span(
    llama_context *ctx,
    const llama_token *tokens,
    int32_t count,
    int32_t start_pos,
    bool compute_last_logits,
    std::string &error_out
) {
    if (count <= 0) {
        return true;
    }

    llama_batch batch = llama_batch_init(kBatchSize, 0, 1);
    int32_t offset = 0;
    while (offset < count) {
        const int32_t chunk = std::min(kBatchSize, count - offset);
        batch.n_tokens = chunk;
        for (int32_t i = 0; i < chunk; ++i) {
            batch.token[i] = tokens[offset + i];
            batch.pos[i] = start_pos + offset + i;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            const bool is_final = compute_last_logits && (offset + i == count - 1);
            batch.logits[i] = is_final ? 1 : 0;
        }

        if (llama_decode(ctx, batch) != 0) {
            llama_batch_free(batch);
            error_out = "llama_decode failed during prompt prefill.";
            return false;
        }
        offset += chunk;
    }

    llama_batch_free(batch);
    return true;
}

std::string token_to_piece(const llama_vocab *vocab, llama_token token) {
    std::vector<char> buf(64);
    int32_t n = llama_token_to_piece(
        vocab,
        token,
        buf.data(),
        static_cast<int32_t>(buf.size()),
        /* lstrip = */ 0,
        /* special = */ false
    );
    if (n < 0) {
        buf.resize(static_cast<size_t>(-n));
        n = llama_token_to_piece(
            vocab,
            token,
            buf.data(),
            static_cast<int32_t>(buf.size()),
            /* lstrip = */ 0,
            /* special = */ false
        );
    }
    if (n <= 0) {
        return {};
    }
    return std::string(buf.data(), static_cast<size_t>(n));
}

// True once the output is an output code that no longer code starts with: the grammar then
// accepts nothing but the end of the text.
bool is_output_complete(llama_sampler *grammar_sampler, const llama_vocab *vocab) {
    std::vector<llama_token_data> candidates(static_cast<size_t>(llama_vocab_n_tokens(vocab)));
    for (size_t i = 0; i < candidates.size(); ++i) {
        candidates[i] = {static_cast<llama_token>(i), 0.0f, 0.0f};
    }
    llama_token_data_array array = {candidates.data(), candidates.size(), -1, false};
    llama_sampler_apply(grammar_sampler, &array);

    // The grammar sets the logit of every token it rejects to -infinity.
    return std::none_of(candidates.begin(), candidates.end(), [vocab](const llama_token_data &candidate) {
        return candidate.logit == 0.0f && !llama_vocab_is_eog(vocab, candidate.id);
    });
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeReadDecisionType(
    JNIEnv *env,
    jobject /* thiz */,
    jstring model_path_jstr
) {
    const std::string type = read_decision_type(jstring_to_utf8(env, model_path_jstr));
    return type.empty() ? nullptr : env->NewStringUTF(type.c_str());
}

JNIEXPORT jlong JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeLoadModel(
    JNIEnv *env,
    jobject /* thiz */,
    jstring model_path_jstr,
    jint context_size,
    jint threads
) {
    if (!ensure_backend_initialized()) {
        env->ThrowNew(
            env->FindClass("java/lang/IllegalStateException"),
            "No llama.cpp CPU library could be loaded on this device. Reinstall the app and try again."
        );
        return 0;
    }

    const std::string model_path = jstring_to_utf8(env, model_path_jstr);
    if (model_path.empty()) {
        LOGE("Model path is empty.");
        return 0;
    }

    llama_model_params model_params = llama_model_default_params();

    llama_model *model = llama_model_load_from_file(model_path.c_str(), model_params);
    if (model == nullptr) {
        LOGE("Failed to load GGUF model from %s", model_path.c_str());
        return 0;
    }

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(std::max<int32_t>(context_size, 128));
    ctx_params.n_batch = static_cast<uint32_t>(kBatchSize);
    if (is_decision_model(model)) {
        configure_decision_context(ctx_params);
    }
    ctx_params.n_threads = std::max<int32_t>(threads, 1);
    ctx_params.n_threads_batch = std::max<int32_t>(threads, 1);

    llama_context *ctx = llama_init_from_model(model, ctx_params);
    if (ctx == nullptr) {
        LOGE("Failed to initialize llama_context for %s", model_path.c_str());
        llama_model_free(model);
        return 0;
    }

    auto *session = new LlamaSession();
    session->model = model;
    session->ctx = ctx;
    session->vocab = llama_model_get_vocab(model);
    session->n_ctx = static_cast<int32_t>(llama_n_ctx(ctx));
    llama_set_abort_callback(ctx, is_abort_requested, session);

    LOGI("Loaded GGUF model %s (n_ctx=%d, threads=%d)", model_path.c_str(), session->n_ctx, threads);
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT jint JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeAllowedCores(
    JNIEnv * /* env */,
    jobject /* thiz */
) {
#ifdef __linux__
    // Pid 0 is the calling thread, whose affinity the inference worker threads inherit.
    cpu_set_t allowed;
    CPU_ZERO(&allowed);
    if (sched_getaffinity(0, sizeof(allowed), &allowed) == 0) {
        return static_cast<jint>(CPU_COUNT(&allowed));
    }
#endif
    // 0 when unknown.
    return static_cast<jint>(std::thread::hardware_concurrency());
}

JNIEXPORT void JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeSetThreadCount(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle,
    jint threads
) {
    if (handle == 0) {
        return;
    }
    auto *session = reinterpret_cast<LlamaSession *>(handle);
    llama_set_n_threads(session->ctx, threads, threads);
}

JNIEXPORT void JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeFreeModel(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle
) {
    if (handle == 0) {
        return;
    }
    auto *session = reinterpret_cast<LlamaSession *>(handle);
    if (session->ctx != nullptr) {
        llama_free(session->ctx);
        session->ctx = nullptr;
    }
    if (session->model != nullptr) {
        llama_model_free(session->model);
        session->model = nullptr;
    }
    delete session;
}

JNIEXPORT jint JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeCountTokens(
    JNIEnv *env,
    jobject /* thiz */,
    jlong handle,
    jstring text_jstr,
    jboolean add_special
) {
    if (handle == 0) {
        return 0;
    }
    auto *session = reinterpret_cast<LlamaSession *>(handle);
    const std::string text = jstring_to_utf8(env, text_jstr);
    if (text.empty()) {
        return 0;
    }
    const auto tokens = tokenize_text(session->vocab, text, add_special == JNI_TRUE);
    return static_cast<jint>(tokens.size());
}

JNIEXPORT jstring JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeGenerate(
    JNIEnv *env,
    jobject /* thiz */,
    jlong handle,
    jstring prompt_prefix_jstr,
    jstring unit_suffix_jstr,
    jstring gbnf_grammar_jstr,
    jint max_tokens,
    jfloat temperature
) {
    if (handle == 0) {
        return nullptr;
    }
    auto *session = reinterpret_cast<LlamaSession *>(handle);
    session->last_error.clear();
    session->last_reused_prefix_tokens = 0;

    const std::string prompt_prefix = jstring_to_utf8(env, prompt_prefix_jstr);
    const std::string unit_suffix = jstring_to_utf8(env, unit_suffix_jstr);
    const std::string grammar = jstring_to_utf8(env, gbnf_grammar_jstr);
    const int32_t max_new_tokens = std::max<int32_t>(max_tokens, 1);

    std::vector<llama_token> prefix_tokens = tokenize_text(
        session->vocab,
        prompt_prefix,
        /* add_special = */ true
    );
    std::vector<llama_token> suffix_tokens = tokenize_text(
        session->vocab,
        unit_suffix,
        /* add_special = */ false
    );

    // Defense-in-depth context budget guard: never overflow n_ctx.
    const int32_t max_prompt_tokens = std::max<int32_t>(1, session->n_ctx - max_new_tokens - 1);
    if (static_cast<int32_t>(prefix_tokens.size()) > max_prompt_tokens) {
        prefix_tokens.resize(static_cast<size_t>(max_prompt_tokens));
        suffix_tokens.clear();
    } else if (static_cast<int32_t>(prefix_tokens.size() + suffix_tokens.size()) > max_prompt_tokens) {
        const size_t allowed_suffix = static_cast<size_t>(max_prompt_tokens) - prefix_tokens.size();
        suffix_tokens.resize(allowed_suffix);
    }

    if (prefix_tokens.empty() && suffix_tokens.empty()) {
        session->last_error = "Prompt tokenized to zero tokens.";
        return nullptr;
    }

    // Compute longest common prefix (LCP) with the cached KV prefix for fast batch reuse.
    size_t lcp = 0;
    const size_t max_lcp = std::min(session->cached_prefix_tokens.size(), prefix_tokens.size());
    while (lcp < max_lcp && session->cached_prefix_tokens[lcp] == prefix_tokens[lcp]) {
        ++lcp;
    }

    // If the entire prompt equals the cached prefix and there is no suffix, back up 1 token
    // so we still compute logits for the final prompt position.
    const size_t total_tokens = prefix_tokens.size() + suffix_tokens.size();
    if (lcp == total_tokens && lcp > 0) {
        --lcp;
    }

    llama_memory_t mem = llama_get_memory(session->ctx);
    if (!llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(lcp), -1)) {
        // Qwen3.5 and LFM models cannot rewind part of their state, so read the whole prompt again.
        llama_memory_clear(mem, /* data = */ true);
        lcp = 0;
    }
    session->last_reused_prefix_tokens = static_cast<int32_t>(lcp);

    // Build the uncached tail tokens (uncached portion of prefix + full suffix).
    std::vector<llama_token> tail_tokens;
    tail_tokens.reserve(total_tokens - lcp);
    for (size_t i = lcp; i < prefix_tokens.size(); ++i) {
        tail_tokens.push_back(prefix_tokens[i]);
    }
    for (llama_token tok : suffix_tokens) {
        tail_tokens.push_back(tok);
    }

    if (!decode_token_span(
            session->ctx,
            tail_tokens.data(),
            static_cast<int32_t>(tail_tokens.size()),
            static_cast<int32_t>(lcp),
            /* compute_last_logits = */ true,
            session->last_error)) {
        session->cached_prefix_tokens.clear();
        return nullptr;
    }

    // Record the prompt prefix in the cache so subsequent units in the batch reuse it.
    session->cached_prefix_tokens = prefix_tokens;

    // Build sampler chain: optional GBNF grammar constraint + deterministic greedy decoding.
    llama_sampler_chain_params chain_params = llama_sampler_chain_default_params();
    llama_sampler *sampler = llama_sampler_chain_init(chain_params);
    llama_sampler *grammar_sampler = nullptr;  // Owned by the chain.
    if (!grammar.empty()) {
        grammar_sampler = llama_sampler_init_grammar(
            session->vocab,
            grammar.c_str(),
            "root"
        );
        if (grammar_sampler == nullptr) {
            llama_sampler_free(sampler);
            session->last_error = "Failed to initialize GBNF grammar sampler.";
            return nullptr;
        }
        llama_sampler_chain_add(sampler, grammar_sampler);
    }

    if (temperature <= 0.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    std::string generated;
    int32_t cur_pos = static_cast<int32_t>(total_tokens);
    llama_batch next_batch = llama_batch_init(1, 0, 1);

    for (int32_t step = 0; step < max_new_tokens; ++step) {
        const llama_token next_token = llama_sampler_sample(sampler, session->ctx, -1);
        if (llama_vocab_is_eog(session->vocab, next_token)) {
            break;
        }

        generated += token_to_piece(session->vocab, next_token);

        if (step + 1 >= max_new_tokens || cur_pos >= session->n_ctx) {
            break;
        }
        if (grammar_sampler != nullptr && is_output_complete(grammar_sampler, session->vocab)) {
            break;
        }

        next_batch.n_tokens = 1;
        next_batch.token[0] = next_token;
        next_batch.pos[0] = cur_pos;
        next_batch.n_seq_id[0] = 1;
        next_batch.seq_id[0][0] = 0;
        next_batch.logits[0] = 1;

        if (llama_decode(session->ctx, next_batch) != 0) {
            session->last_error = "llama_decode failed during token generation.";
            llama_batch_free(next_batch);
            llama_sampler_free(sampler);
            return nullptr;
        }
        ++cur_pos;
    }

    llama_batch_free(next_batch);
    llama_sampler_free(sampler);

    return env->NewStringUTF(generated.c_str());
}

JNIEXPORT jint JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeCountPromptTokens(
    JNIEnv *env,
    jobject /* thiz */,
    jlong handle,
    jbyteArray prompt_utf8
) {
    if (handle == 0) {
        return 0;
    }
    return count_prompt_tokens(reinterpret_cast<LlamaSession *>(handle)->ctx, bytes_to_string(env, prompt_utf8));
}

JNIEXPORT jfloatArray JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeDecide(
    JNIEnv *env,
    jobject /* thiz */,
    jlong handle,
    jbyteArray prompt_utf8,
    jobjectArray options_utf8
) {
    if (handle == 0) {
        return nullptr;
    }
    auto *session = reinterpret_cast<LlamaSession *>(handle);
    session->last_error.clear();

    std::vector<std::string> options;
    for (jsize i = 0; i < env->GetArrayLength(options_utf8); ++i) {
        auto option = static_cast<jbyteArray>(env->GetObjectArrayElement(options_utf8, i));
        options.push_back(bytes_to_string(env, option));
        env->DeleteLocalRef(option);
    }

    std::vector<float> probabilities;
    if (!decide(session->ctx, bytes_to_string(env, prompt_utf8), options, probabilities, session->last_error)) {
        return nullptr;
    }
    const auto count = static_cast<jsize>(probabilities.size());
    jfloatArray result = env->NewFloatArray(count);
    if (result != nullptr) {
        env->SetFloatArrayRegion(result, 0, count, probabilities.data());
    }
    return result;
}

JNIEXPORT void JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeSetAbortRequested(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle,
    jboolean requested
) {
    if (handle == 0) {
        return;
    }
    auto *session = reinterpret_cast<LlamaSession *>(handle);
    session->abort_requested.store(requested == JNI_TRUE, std::memory_order_relaxed);
}

JNIEXPORT jstring JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeGetLastError(
    JNIEnv *env,
    jobject /* thiz */,
    jlong handle
) {
    if (handle == 0) {
        return nullptr;
    }
    auto *session = reinterpret_cast<LlamaSession *>(handle);
    if (session->last_error.empty()) {
        return nullptr;
    }
    return env->NewStringUTF(session->last_error.c_str());
}

JNIEXPORT jint JNICALL
Java_com_screen_classifier_classifier_JniLlamaCppBridge_nativeGetLastReusedPrefixTokens(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle
) {
    if (handle == 0) {
        return 0;
    }
    auto *session = reinterpret_cast<LlamaSession *>(handle);
    return static_cast<jint>(session->last_reused_prefix_tokens);
}

}  // extern "C"
