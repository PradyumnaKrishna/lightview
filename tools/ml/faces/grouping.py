# SPDX-License-Identifier: GPL-3.0-or-later
"""How strict must face grouping be for a library of N faces? And how often would a
"Same person?" suggestion be right?

People groups faces with DBSCAN on a k-nearest-neighbour graph (k 16): a core face has at least
3 neighbours within the threshold t, and groups grow through core faces only. The more faces, the
more chances that two different people's faces chain together, so t must rise with N. This
script finds, for library sizes from 1,000 to the pooled 37,059 faces, the loosest t that keeps
groups clean, and fits t(N) for the app. Then, at that t, it measures suggestions: a face left out
of every group (or in a group under 3 photos) is suggested for the group of its nearest core face
when their similarity is at least t - margin; a suggestion is right when that group's most common
person is the face's own.

"Clean" means pair precision at least 99% and at most 0.5% of grouped faces in someone else's
group. Data: SCRFD + MobileFaceNet vectors of LFW, CALFW and CPLFW (public), from the spike's
.cache/ml/out/faces-*.npz. A family library holds a few people with many photos among many
strangers, so each test library takes about 60% of its faces from people with 10 or more (whole
people, drawn at random) and the rest from the others; each size is three draws, and t only rises
with N. The full pooled set closes the table as it is. Still public faces, not a family's: the
fit is a starting point, re-checked in use.

Usage: tools/ml/env.sh python -I tools/ml/faces/grouping.py
Writes .cache/ml/out/faces-grouping.md.
"""

import re
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[3]
OUT = ROOT / ".cache/ml/out"
K, CORE, MIN_PHOTOS = 16, 3, 3
SIZES = (1_000, 2_000, 4_000, 8_000, 14_000)
DENSE, FAMILY_SHARE, DRAWS = 10, 0.6, 3
THRESHOLDS = np.round(np.arange(0.30, 0.701, 0.01), 2)
PRECISION, FOREIGN = 0.99, 0.005
MARGINS = (0.04, 0.08, 0.12)


def load() -> tuple[np.ndarray, np.ndarray]:
    """Unit vectors of every face SCRFD found in the three sets, and each face's person."""
    sets = [np.load(OUT / f"faces-{name}.npz") for name in ("lfw", "calfw", "cplfw")]
    people = np.concatenate([[re.sub(r"_\d+\.jpg$", "", n.split("/")[0]) for n in d["names"]] for d in sets])
    v = np.concatenate([d["scrfd_mbf"] for d in sets]).astype(np.float32)
    found = ~np.isnan(v[:, 0])
    v, people = v[found], people[found]
    return v / np.linalg.norm(v, axis=1, keepdims=True), people


def neighbours(v: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """Each face's k nearest others by cosine, and their similarities."""
    n = len(v)
    idx, score = np.empty((n, K), np.int64), np.empty((n, K), np.float32)
    for start in range(0, n, 2048):
        s = v[start : start + 2048] @ v.T
        s[np.arange(len(s)), np.arange(start, start + len(s))] = -np.inf
        top = np.argpartition(-s, K, axis=1)[:, :K]
        idx[start : start + 2048], score[start : start + 2048] = top, np.take_along_axis(s, top, 1)
    return idx, score


def group(idx: np.ndarray, score: np.ndarray, t: float) -> tuple[np.ndarray, np.ndarray]:
    """Group labels (-1: in no group) and which faces are core, visiting faces in order."""
    close = score >= t
    core = close.sum(1) >= CORE
    labels = np.full(len(idx), -1)
    next_label = 0
    for seed in np.flatnonzero(core):
        if labels[seed] != -1:
            continue
        labels[seed], stack = next_label, [seed]
        while stack:
            face = stack.pop()
            if core[face]:
                for other in idx[face][close[face]]:
                    if labels[other] == -1:
                        labels[other] = next_label
                        stack.append(other)
        next_label += 1
    # Groups under MIN_PHOTOS faces don't show: their faces count as in no group.
    sizes = np.bincount(labels[labels >= 0], minlength=next_label)
    labels[(labels >= 0) & (sizes[np.maximum(labels, 0)] < MIN_PHOTOS)] = -1
    return labels, core


def quality(labels: np.ndarray, people: np.ndarray) -> tuple[float, float, float]:
    """Pair precision, pair recall (of same-person pairs in the set) and the share of grouped
    faces in a group whose most common person is someone else."""
    grouped = labels >= 0
    pairs = same = foreign = 0
    for g in np.unique(labels[grouped]):
        counts = np.unique(people[labels == g], return_counts=True)[1]
        pairs += counts.sum() * (counts.sum() - 1) // 2
        same += int((counts * (counts - 1) // 2).sum())
        foreign += counts.sum() - counts.max()
    per_person = np.unique(people, return_counts=True)[1]
    all_same = int((per_person * (per_person - 1) // 2).sum())
    return (same / pairs if pairs else 1.0), same / all_same, foreign / max(1, grouped.sum())


def suggestions(v, labels, core, people, t, margin) -> tuple[int, float]:
    """Faces in no group, suggested for the group of their nearest core face within t - margin:
    how many, and how many of those are right."""
    dominant = {g: np.unique(people[labels == g], return_counts=True) for g in np.unique(labels[labels >= 0])}
    dominant = {g: names[np.argmax(n)] for g, (names, n) in dominant.items()}
    anchors = np.flatnonzero(core & (labels >= 0))
    if len(anchors) == 0:
        return 0, 0.0
    loose = np.flatnonzero(labels < 0)
    made = right = 0
    for start in range(0, len(loose), 2048):
        faces = loose[start : start + 2048]
        s = v[faces] @ v[anchors].T
        best = s.argmax(1)
        ok = s[np.arange(len(faces)), best] >= t - margin
        for face, anchor in zip(faces[ok], anchors[best[ok]]):
            made += 1
            right += dominant[labels[anchor]] == people[face]
    return made, (right / made if made else 0.0)


def library(people_all: np.ndarray, n: int, rng: np.random.Generator) -> np.ndarray:
    """Indices of a family-like library of about [n] faces: whole people with DENSE or more faces
    for FAMILY_SHARE of it, whole other people for the rest."""
    names, inverse, counts = np.unique(people_all, return_inverse=True, return_counts=True)
    picked = []
    for pool, share in ((np.flatnonzero(counts >= DENSE), FAMILY_SHARE), (np.flatnonzero(counts < DENSE), 1 - FAMILY_SHARE)):
        total = 0
        for person in rng.permutation(pool):
            if total >= n * share:
                break
            faces = np.flatnonzero(inverse == person)
            picked.append(faces)
            total += len(faces)
    return np.sort(np.concatenate(picked))


def clean_threshold(v: np.ndarray, people: np.ndarray):
    """The loosest clean threshold for these faces, with its labels, core faces and quality."""
    idx, score = neighbours(v)
    for t in THRESHOLDS:
        labels, core = group(idx, score, t)
        precision, recall, foreign = quality(labels, people)
        if precision >= PRECISION and foreign <= FOREIGN:
            return t, labels, core, precision, recall, foreign
    return None


def main() -> None:
    v_all, people_all = load()
    rng = np.random.default_rng(7)
    lines = [
        f"SCRFD + MobileFaceNet, {len(v_all):,} faces of {len(np.unique(people_all)):,} people (LFW + CALFW + CPLFW).",
        f"Clean: pair precision >= {PRECISION:.0%} and <= {FOREIGN:.1%} of grouped faces in someone else's group; groups of {MIN_PHOTOS}+ photos.",
        f"Libraries: {FAMILY_SHARE:.0%} of faces from people with {DENSE}+, the rest strangers; {DRAWS} draws each, means shown.",
        "",
        "| Faces | Clean t (draws) | t used | Pair precision | Pair recall | Foreign | "
        + " | ".join(f"Suggestions at t-{m:.2f} (right)" for m in MARGINS)
        + " |",
        "|---|---|---|---|---|---|" + "---|" * len(MARGINS),
    ]
    fit, floor = [], 0.0
    plans = [(n, [library(people_all, n, rng) for _ in range(DRAWS)]) for n in SIZES] + [(len(v_all), [np.arange(len(v_all))])]
    for n, draws in plans:
        found = [clean_threshold(v_all[pick], people_all[pick]) for pick in draws]
        if any(f is None for f in found):
            lines.append(f"| {n:,} | none up to {THRESHOLDS[-1]} | | | | |" + " |" * len(MARGINS))
            continue
        t_used = max(floor, max(f[0] for f in found))
        floor = t_used
        rows = []
        for pick in draws:
            v, people = v_all[pick], people_all[pick]
            labels, core = group(*neighbours(v), t_used)
            rows.append((quality(labels, people), [suggestions(v, labels, core, people, t_used, m) for m in MARGINS]))
        mean = lambda xs: sum(xs) / len(xs)  # noqa: E731
        precision, recall, foreign = (mean([r[0][k] for r in rows]) for k in range(3))
        sugg = [(mean([r[1][j][0] for r in rows]), mean([r[1][j][1] for r in rows])) for j in range(len(MARGINS))]
        size = mean([len(p) for p in draws])
        fit.append((size, t_used))
        lines.append(
            f"| {size:,.0f} | {', '.join(f'{f[0]:.2f}' for f in found)} | {t_used:.2f} | {precision:.1%} | {recall:.1%} | {foreign:.2%} | "
            + " | ".join(f"{count:,.0f} ({ok:.0%})" for count, ok in sugg)
            + " |"
        )
    if len(fit) >= 2:
        n, t = np.array(fit, float).T
        slope, intercept = np.polyfit(np.log10(n), t, 1)
        lines += ["", f"Fit: t(N) = {intercept:.3f} + {slope:.3f} x log10(N), N = faces in the library."]
    text = "\n".join(lines) + "\n"
    (OUT / "faces-grouping.md").write_text(text)
    print(text)


if __name__ == "__main__":
    main()
