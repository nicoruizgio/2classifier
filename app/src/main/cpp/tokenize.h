#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "llama.h"

// The tokens of `text`, in which special tokens such as <|im_end|> are recognised. Empty on failure.
// `add_special` adds the tokens that the model expects around a text, such as a start token.
inline std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text, bool add_special) {
    if (text.empty()) {
        return {};
    }
    const auto run = [&](std::vector<llama_token> &tokens) {
        return llama_tokenize(
            vocab,
            text.c_str(),
            static_cast<int32_t>(text.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            add_special,
            /* parse_special = */ true
        );
    };
    std::vector<llama_token> tokens(text.size() + 2);
    int32_t count = run(tokens);
    if (count < 0 && count != INT32_MIN) {
        // The buffer was too small, and the result is the size it needs.
        tokens.resize(static_cast<size_t>(-count));
        count = run(tokens);
    }
    tokens.resize(count > 0 ? static_cast<size_t>(count) : 0);
    return tokens;
}
