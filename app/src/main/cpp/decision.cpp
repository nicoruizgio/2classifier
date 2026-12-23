#include "decision.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>

#include "gguf.h"

namespace {

std::string metadata(const llama_model *model, const std::string &key) {
    char value[256];
    return llama_model_meta_val_str(model, key.c_str(), value, sizeof(value)) < 0 ? "" : value;
}

std::string decision_key(const std::string &architecture, const std::string &name) {
    return architecture + ".decision." + name;
}

// The prompt writes its own start token, so the tokenizer adds none.
std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text) {
    const auto length = static_cast<int32_t>(text.size());
    std::vector<llama_token> tokens(text.size() + 1);
    const int32_t count = llama_tokenize(
        vocab,
        text.c_str(),
        length,
        tokens.data(),
        static_cast<int32_t>(tokens.size()),
        /* add_special = */ false,
        /* parse_special = */ true
    );
    tokens.resize(static_cast<size_t>(std::max<int32_t>(count, 0)));
    return tokens;
}

// The model file can have a temperature for a range of option counts, and has one for all counts.
float choice_temperature(const llama_model *model, size_t option_count) {
    const std::string range = option_count <= 2 ? "2" : option_count <= 5 ? "3_5" : option_count <= 10 ? "6_10" : "11";
    const std::string architecture = metadata(model, "general.architecture");
    for (const std::string &name : {"temperature.choice." + range, std::string("temperature.choice")}) {
        const std::string value = metadata(model, decision_key(architecture, name));
        if (!value.empty()) {
            return std::strtof(value.c_str(), nullptr);
        }
    }
    return 1.0f;
}

}  // namespace

std::string read_decision_type(const std::string &model_path) {
    gguf_init_params params = {/* no_alloc = */ true, /* ctx = */ nullptr};
    gguf_context *file = gguf_init_from_file(model_path.c_str(), params);
    if (file == nullptr) {
        return {};
    }
    const auto read_string = [file](const std::string &key) -> std::string {
        const int64_t id = gguf_find_key(file, key.c_str());
        return id >= 0 && gguf_get_kv_type(file, id) == GGUF_TYPE_STRING ? gguf_get_val_str(file, id) : "";
    };
    const std::string type = read_string(decision_key(read_string("general.architecture"), "type"));
    gguf_free(file);
    return type;
}

bool is_decision_model(const llama_model *model) {
    return !metadata(model, decision_key(metadata(model, "general.architecture"), "type")).empty();
}

void configure_decision_context(llama_context_params &params) {
    params.n_batch = params.n_ctx;
    params.n_ubatch = params.n_ctx;
    params.n_outputs_max = 1;  // The answer is read at the last token only.
}

int32_t count_prompt_tokens(const llama_context *ctx, const std::string &prompt) {
    return static_cast<int32_t>(tokenize(llama_model_get_vocab(llama_get_model(ctx)), prompt).size());
}

bool decide(
    llama_context *ctx,
    const std::string &prompt,
    const std::vector<std::string> &options,
    std::vector<float> &probabilities_out,
    std::string &error_out
) {
    const llama_model *model = llama_get_model(ctx);
    const llama_vocab *vocab = llama_model_get_vocab(model);

    const float temperature = choice_temperature(model, options.size());
    if (options.empty() || !(temperature > 0.0f)) {
        error_out = options.empty() ? "A decision needs options." : "The model file has an invalid temperature.";
        return false;
    }

    // The model may answer with an option's code or with the code after a space.
    std::vector<std::vector<llama_token>> option_tokens;
    for (const std::string &option : options) {
        std::vector<llama_token> tokens = tokenize(vocab, option);
        if (tokens.size() != 1) {
            error_out = "Option '" + option + "' is not a single token.";
            return false;
        }
        const std::vector<llama_token> after_space = tokenize(vocab, " " + option);
        if (after_space.size() == 1) {
            tokens.push_back(after_space[0]);
        }
        option_tokens.push_back(tokens);
    }

    std::vector<llama_token> tokens = tokenize(vocab, prompt);
    const size_t max_tokens = std::min(llama_n_ctx(ctx), llama_n_ubatch(ctx));
    if (tokens.empty() || tokens.size() > max_tokens) {
        error_out = "The prompt has " + std::to_string(tokens.size()) + " tokens, but the model can read 1 to " +
            std::to_string(max_tokens) + ".";
        return false;
    }

    llama_memory_clear(llama_get_memory(ctx), /* data = */ true);
    const int32_t status = llama_decode(ctx, llama_batch_get_one(tokens.data(), static_cast<int32_t>(tokens.size())));
    if (status != 0) {
        error_out = "llama_decode failed during a decision (" + std::to_string(status) + ").";
        return false;
    }
    const float *logits = llama_get_logits_ith(ctx, -1);
    if (logits == nullptr) {
        error_out = "The model gave no scores.";
        return false;
    }

    std::vector<double> weights;
    for (const std::vector<llama_token> &group : option_tokens) {
        double score = -INFINITY;
        for (const llama_token token : group) {
            if (!std::isfinite(logits[token])) {
                error_out = "The model could not score the options.";
                return false;
            }
            score = std::max(score, static_cast<double>(logits[token]));
        }
        weights.push_back(score);
    }
    const double best = *std::max_element(weights.begin(), weights.end());
    double total = 0.0;
    for (double &weight : weights) {
        weight = std::exp((weight - best) / temperature);
        total += weight;
    }
    probabilities_out.clear();
    for (const double weight : weights) {
        probabilities_out.push_back(static_cast<float>(weight / total));
    }
    return true;
}
