#include <android/log.h>
#include <jni.h>
#include <unistd.h>
#include <algorithm>
#include <atomic>
#include <cstring>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include "chat.h"
#include "common.h"
#include "llama.h"
#include "sampling.h"

#define TAG "HelperLlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

std::mutex g_engine_mutex;
std::atomic<bool> g_abort_requested{false};
bool g_backend_initialized = false;

llama_model * g_model = nullptr;
llama_context * g_context = nullptr;
common_batch g_batch;
common_chat_templates_ptr g_chat_templates;
common_sampler * g_sampler = nullptr;

int g_active_n_ctx = 2048;
constexpr int kBatchSize = 256;
constexpr int kOverflowHeadroom = 8;

llama_pos g_current_pos = 0;
llama_pos g_stop_pos = 0;
std::string g_cached_utf8;
std::string g_last_error;

void android_llama_log(enum ggml_log_level level, const char * text, void * /*user_data*/) {
    if (!text) return;
    int prio = ANDROID_LOG_DEBUG;
    if (level == GGML_LOG_LEVEL_ERROR) prio = ANDROID_LOG_ERROR;
    else if (level == GGML_LOG_LEVEL_WARN) prio = ANDROID_LOG_WARN;
    else if (level == GGML_LOG_LEVEL_INFO) prio = ANDROID_LOG_INFO;
    __android_log_print(prio, TAG, "%s", text);
}

bool is_valid_utf8(const char * string) {
    if (!string) return true;
    const auto * bytes = reinterpret_cast<const unsigned char *>(string);
    int num = 0;
    while (*bytes != 0x00) {
        if ((*bytes & 0x80) == 0x00) num = 1;
        else if ((*bytes & 0xE0) == 0xC0) num = 2;
        else if ((*bytes & 0xF0) == 0xE0) num = 3;
        else if ((*bytes & 0xF8) == 0xF0) num = 4;
        else return false;
        bytes += 1;
        for (int i = 1; i < num; ++i) {
            if ((*bytes & 0xC0) != 0x80) return false;
            bytes += 1;
        }
    }
    return true;
}

void unload_locked() {
    g_abort_requested.store(true);
    g_cached_utf8.clear();
    g_current_pos = 0;
    g_stop_pos = 0;

    if (g_sampler) {
        common_sampler_free(g_sampler);
        g_sampler = nullptr;
    }
    g_chat_templates.reset();
    g_batch = common_batch();

    if (g_context) {
        llama_free(g_context);
        g_context = nullptr;
    }
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}

int decode_tokens(
    llama_context * ctx,
    common_batch & batch,
    const llama_tokens & tokens,
    llama_pos start_pos,
    bool compute_last_logit
) {
    const int total = static_cast<int>(tokens.size());
    for (int i = 0; i < total; i += kBatchSize) {
        if (g_abort_requested.load()) return -3;
        const int chunk = std::min(total - i, kBatchSize);
        batch.clear();
        for (int j = 0; j < chunk; ++j) {
            const bool want_logit = compute_last_logit && (i + j == total - 1);
            batch.add(tokens[i + j], start_pos + i + j, 0, want_logit);
        }
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            return -2;
        }
    }
    return 0;
}

std::string build_qwen_chatml_prompt(const std::string & system_prompt, const std::string & user_prompt) {
    if (g_chat_templates && common_chat_templates_was_explicit(g_chat_templates.get())) {
        std::vector<common_chat_msg> msgs;
        common_chat_msg sys_msg;
        sys_msg.role = "system";
        sys_msg.content = system_prompt;
        std::string sys_fmt = common_chat_format_single(g_chat_templates.get(), msgs, sys_msg, false, false);
        msgs.push_back(sys_msg);

        common_chat_msg usr_msg;
        usr_msg.role = "user";
        usr_msg.content = user_prompt;
        std::string usr_fmt = common_chat_format_single(g_chat_templates.get(), msgs, usr_msg, true, false);
        return sys_fmt + usr_fmt;
    }

    std::ostringstream oss;
    oss << "<|im_start|>system\n" << system_prompt << "<|im_end|>\n"
        << "<|im_start|>user\n" << user_prompt << "<|im_end|>\n"
        << "<|im_start|>assistant\n";
    return oss.str();
}

} // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_helperos_app_llm_LlamaNativeBridge_nativeInitBackend(JNIEnv * /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    if (g_backend_initialized) return;
    llama_log_set(android_llama_log, nullptr);
    llama_backend_init();
    g_backend_initialized = true;
    LOGI("llama.cpp backend initialized");
}

extern "C" JNIEXPORT jint JNICALL
Java_com_helperos_app_llm_LlamaNativeBridge_nativeLoadModel(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring jmodel_path,
    jint context_size,
    jint threads
) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    g_last_error.clear();

    if (!g_backend_initialized) {
        llama_log_set(android_llama_log, nullptr);
        llama_backend_init();
        g_backend_initialized = true;
    }

    unload_locked();

    const char * raw_path = env->GetStringUTFChars(jmodel_path, nullptr);
    std::string model_path(raw_path ? raw_path : "");
    if (raw_path) env->ReleaseStringUTFChars(jmodel_path, raw_path);

    if (model_path.empty()) {
        g_last_error = "Model file path is empty.";
        return -1;
    }

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;

    llama_model * model = llama_model_load_from_file(model_path.c_str(), mparams);
    if (!model) {
        g_last_error = "Failed to open or parse GGUF model file. Verify format and ARM64 quantization compatibility.";
        LOGE("%s", g_last_error.c_str());
        return -1;
    }

    const int n_ctx_train = llama_model_n_ctx_train(model);
    int requested_ctx = std::max(512, static_cast<int>(context_size));
    if (n_ctx_train > 0 && requested_ctx > n_ctx_train) {
        requested_ctx = n_ctx_train;
    }

    const int cpu_count = std::max(2, static_cast<int>(sysconf(_SC_NPROCESSORS_ONLN)));
    const int safe_threads = threads > 0 ? std::min(threads, cpu_count) : std::clamp(cpu_count - 2, 2, 6);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = requested_ctx;
    cparams.n_batch = kBatchSize;
    cparams.n_ubatch = kBatchSize;
    cparams.n_threads = safe_threads;
    cparams.n_threads_batch = safe_threads;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        llama_model_free(model);
        g_last_error = "Insufficient RAM to allocate KV cache for requested context size.";
        LOGE("%s", g_last_error.c_str());
        return -2;
    }

    g_model = model;
    g_context = ctx;
    g_active_n_ctx = requested_ctx;
    g_batch = common_batch(ctx);
    g_chat_templates = common_chat_templates_init(model, "");

    LOGI("Loaded GGUF model successfully (ctx=%d, threads=%d)", g_active_n_ctx, safe_threads);
    return 0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_helperos_app_llm_LlamaNativeBridge_nativeGetModelInfo(JNIEnv * env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    if (!g_model || !g_context) {
        return env->NewStringUTF("");
    }
    char desc[192] = {0};
    llama_model_desc(g_model, desc, sizeof(desc));
    const double size_mb = static_cast<double>(llama_model_size(g_model)) / (1024.0 * 1024.0);
    std::ostringstream oss;
    oss << desc << " | " << static_cast<long>(size_mb) << " MB | ctx " << g_active_n_ctx;
    return env->NewStringUTF(oss.str().c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_helperos_app_llm_LlamaNativeBridge_nativeGetLastError(JNIEnv * env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    return env->NewStringUTF(g_last_error.c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_helperos_app_llm_LlamaNativeBridge_nativeBeginCompletion(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring jsystem_prompt,
    jstring juser_prompt,
    jint max_tokens,
    jfloat temperature
) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    g_last_error.clear();

    if (!g_model || !g_context) {
        g_last_error = "No GGUF model is loaded.";
        return -1;
    }

    g_abort_requested.store(false);
    g_cached_utf8.clear();
    g_current_pos = 0;

    llama_memory_clear(llama_get_memory(g_context), false);

    if (g_sampler) {
        common_sampler_free(g_sampler);
        g_sampler = nullptr;
    }

    common_params_sampling sparams;
    sparams.temp = temperature;
    sparams.top_p = 0.9f;
    sparams.top_k = 40;
    sparams.penalty_repeat = 1.12f;
    g_sampler = common_sampler_init(g_model, sparams);
    if (!g_sampler) {
        g_last_error = "Failed to initialize token sampler.";
        return -2;
    }

    const char * raw_sys = env->GetStringUTFChars(jsystem_prompt, nullptr);
    const char * raw_usr = env->GetStringUTFChars(juser_prompt, nullptr);
    std::string sys_str(raw_sys ? raw_sys : "");
    std::string usr_str(raw_usr ? raw_usr : "");
    if (raw_sys) env->ReleaseStringUTFChars(jsystem_prompt, raw_sys);
    if (raw_usr) env->ReleaseStringUTFChars(juser_prompt, raw_usr);

    const std::string prompt = build_qwen_chatml_prompt(sys_str, usr_str);
    llama_tokens tokens = common_tokenize(g_context, prompt, true, true);

    const int max_prompt_tokens = std::max(128, g_active_n_ctx - std::max(64, static_cast<int>(max_tokens)) - kOverflowHeadroom);
    if (static_cast<int>(tokens.size()) > max_prompt_tokens) {
        const int trim = static_cast<int>(tokens.size()) - max_prompt_tokens;
        tokens.erase(tokens.begin(), tokens.begin() + trim);
        LOGW("Prompt exceeded budget; trimmed %d oldest tokens", trim);
    }

    const int rc = decode_tokens(g_context, g_batch, tokens, 0, true);
    if (rc != 0) {
        g_last_error = rc == -3 ? "Generation stopped." : "llama_decode failed during prompt prefill.";
        return rc;
    }

    g_current_pos = static_cast<llama_pos>(tokens.size());
    g_stop_pos = std::min(
        static_cast<llama_pos>(g_active_n_ctx - kOverflowHeadroom),
        g_current_pos + std::max(32, static_cast<int>(max_tokens))
    );
    return 0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_helperos_app_llm_LlamaNativeBridge_nativeGenerateNextToken(JNIEnv * env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);

    if (!g_model || !g_context || !g_sampler) {
        return nullptr;
    }
    if (g_abort_requested.load()) {
        return nullptr;
    }
    if (g_current_pos >= g_stop_pos || g_current_pos >= g_active_n_ctx - kOverflowHeadroom) {
        return nullptr;
    }

    const llama_token new_token = common_sampler_sample(g_sampler, g_context, -1);
    common_sampler_accept(g_sampler, new_token, true);

    if (llama_vocab_is_eog(llama_model_get_vocab(g_model), new_token)) {
        return nullptr;
    }

    g_batch.clear();
    g_batch.add(new_token, g_current_pos, 0, true);
    if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, g_batch.get()) != 0) {
        g_last_error = "llama_decode failed during token generation.";
        return nullptr;
    }
    g_current_pos++;

    const std::string piece = common_token_to_piece(g_context, new_token);
    g_cached_utf8 += piece;

    if (is_valid_utf8(g_cached_utf8.c_str())) {
        jstring out = env->NewStringUTF(g_cached_utf8.c_str());
        g_cached_utf8.clear();
        return out;
    }
    return env->NewStringUTF("");
}

extern "C" JNIEXPORT void JNICALL
Java_com_helperos_app_llm_LlamaNativeBridge_nativeAbortGeneration(JNIEnv * /*env*/, jobject /*thiz*/) {
    g_abort_requested.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_helperos_app_llm_LlamaNativeBridge_nativeUnloadModel(JNIEnv * /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    unload_locked();
    LOGI("GGUF model unloaded and memory freed");
}

extern "C" JNIEXPORT void JNICALL
Java_com_helperos_app_llm_LlamaNativeBridge_nativeShutdown(JNIEnv * /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    unload_locked();
    if (g_backend_initialized) {
        llama_backend_free();
        g_backend_initialized = false;
    }
}
