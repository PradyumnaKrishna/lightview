# SPDX-License-Identifier: GPL-3.0-or-later
"""Writes the token IDs Hugging Face's tokenizer gives SigLIP 2's queries, lowercased as the engine
sends them: the reference SentencePieceTest checks the engine's tokenizer against. The IDs stop
before the padding to LENGTH.

Usage, from an environment with transformers and SigLIP 2's tokenizer files:
  python -I tools/fixtures/siglip2_tokens.py <siglip2-base-patch16-224 folder> \
    engine/core/src/test/resources/siglip2-tokens.json
"""
import json
import sys

from transformers import AutoTokenizer

QUERIES = [
    "a dog playing on the beach",
    "Two People Riding Bicycles",
    "Ein Hund spielt am Strand",
    "Größe, Straße und Ärger über Öl",
    "समुद्र तट पर खेलता हुआ कुत्ता",
    "Un perro jugando en la playa al atardecer",
    "日本語のテキストと中文",
    "birthday cake 2024, 3.14159 and 1,000,000",
    "hello, world! (what?) — “quotes” & co. #tag @name",
    "emoji 🐶🏖️ 😀👍🏽 🇮🇳",
    "a  b   c    d",
    "  leading and trailing  ",
    "",
    "   ",
    "tab\there\nnew line\n\n",
    "<eos> <pad> <mask> <start_of_turn> <bos>",
    "aaaa aaaaa zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz",
    "İstanbul ΣΑΣ ǅ Ⅻ ﬁ",
    "a photo of " * 30,
    " ".join(f"word{n}" for n in range(70)),
]


LENGTH = 64


def main() -> None:
    tokenizer = AutoTokenizer.from_pretrained(sys.argv[1])
    cases = [
        (q.lower(), tokenizer(q.lower(), max_length=LENGTH, truncation=True)["input_ids"]) for q in QUERIES
    ]
    lines = ["{", ' "tokenizer": "google/siglip2-base-patch16-224@75de2d55",', f' "length": {LENGTH},', ' "cases": [']
    lines += [
        f'  {{"query": {json.dumps(q, ensure_ascii=False)}, "ids": {json.dumps(ids)}}}' + ("," if i < len(cases) - 1 else "")
        for i, (q, ids) in enumerate(cases)
    ]
    lines += [" ]", "}", ""]
    with open(sys.argv[2], "w", encoding="utf-8") as out:
        out.write("\n".join(lines))


if __name__ == "__main__":
    main()
