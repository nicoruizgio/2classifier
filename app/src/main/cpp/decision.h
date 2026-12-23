#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "llama.h"

// Asks a decision model of type lfm3-d1 (d1-2B) one `choice` question about a text. This is the part of
// llama.cpp's tools/server/server-decision.cpp that such a question needs. Check it against the server with
// scripts/d1_reference.py.

// The decision type in the metadata of a GGUF file, or "" if the file has none or cannot be read.
std::string read_decision_type(const std::string &model_path);

bool is_decision_model(const llama_model *model);

// The model reads the whole prompt at once and in both directions, so the prompt must fit in one micro-batch.
void configure_decision_context(llama_context_params &params);

// The number of tokens that decide() reads for this prompt.
int32_t count_prompt_tokens(const llama_context *ctx, const std::string &prompt);

// Writes one probability per option, in order. Each option is the code shown for it in the prompt, such as "A".
// Returns false and sets error_out on failure, including when the abort callback stops the model.
bool decide(
    llama_context *ctx,
    const std::string &prompt,
    const std::vector<std::string> &options,
    std::vector<float> &probabilities_out,
    std::string &error_out
);
