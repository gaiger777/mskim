"""
필출 3수 백테스트 — "3개 중 최소 1개가 다음 회차 당첨번호(번호1~6)에 나오는가".

· 모든 전략은 회차 t를 예측할 때 t-1회까지의 데이터만 사용한다(워크포워드, 미래 누설 없음).
· 무작위 기준선: 1 - C(42,6)/C(45,6) = 35.63%  (어떤 3개를 골라도 이론상 동일)
· 과최적화 방지: 학습 구간(TRAIN)에서 전략을 고르고, 검증 구간(TEST)에서만 성적을 평가한다.
· 보너스(번호7)는 당첨번호가 아니므로 '전회 보너스' 조건 전략에서만 조건으로 사용한다.

사용:  python3 pick3_backtest.py            (전 전략 백테스트 + 다음 회차 추천)
      python3 pick3_backtest.py sets       (5개 후보군 종류별 비교 — candidate_sets)
"""
import math
import os
import random
from collections import Counter, defaultdict
from itertools import combinations

ROOT = os.path.dirname(os.path.abspath(__file__))
CSV = os.path.join(ROOT, "src", "resources", "lotto.csv")
BASE = 1 - math.comb(42, 6) / math.comb(45, 6)
START = 301          # 이 회차부터 예측 시작 (앞 300회는 워밍업)
SPLIT = 900          # START~SPLIT: 학습, SPLIT+1~끝: 검증


def load():
    draws, bonus = {}, {}
    with open(CSV, encoding="utf-8") as f:
        next(f)
        for ln in f:
            p = ln.strip().split(",")
            if len(p) < 8:
                continue
            try:
                v = list(map(int, p[:8]))
            except ValueError:
                continue
            draws[v[0]] = set(v[1:7]); bonus[v[0]] = v[7]
    nos = sorted(draws)
    return [draws[n] for n in nos], [bonus[n] for n in nos], nos


class State:
    """t-1회까지의 누적 통계를 증분 갱신."""
    def __init__(self):
        self.hist = []; self.bon = []
        self.freq = Counter()
        self.last_seen = {}
        self.gaps = defaultdict(list)
        self.co = defaultdict(Counter)      # 같은 회차 동반
        self.follow = defaultdict(Counter)  # m이 t회 → n이 t+1회
        self.follow_n = Counter()

    def add(self, d, b):
        i = len(self.hist)
        if self.hist:
            for m in self.hist[-1]:
                self.follow_n[m] += 1
                for n in d:
                    self.follow[m][n] += 1
        for n in d:
            if n in self.last_seen:
                self.gaps[n].append(i - self.last_seen[n])
            self.last_seen[n] = i
            self.freq[n] += 1
        for a, c in combinations(d, 2):
            self.co[a][c] += 1; self.co[c][a] += 1
        self.hist.append(d); self.bon.append(b)

    def recent(self, w):
        c = Counter()
        for d in self.hist[-w:]:
            c.update(d)
        return c

    def gap(self, n):
        return len(self.hist) - self.last_seen.get(n, -1)


NUMS = range(1, 46)
PICK_K = 3   # 각 전략이 고르는 개수 (candidate_sets가 일시적으로 바꿈)


def top3(score, s):
    # 동점은 전체 빈도 → 번호 순으로 결정(결정적). 개수는 PICK_K.
    return sorted(NUMS, key=lambda n: (-score(n), -s.freq[n], n))[:PICK_K]


def strategies():
    S = {}
    for w in (5, 10, 20, 30, 50, 100, 200):
        S[f"최근{w}회 강세"] = (lambda w: lambda s: top3(lambda n, c=s.recent(w): c[n], s))(w)
        S[f"최근{w}회 약세"] = (lambda w: lambda s: top3(lambda n, c=s.recent(w): -c[n], s))(w)
    S["전체 누적빈도 상위"] = lambda s: top3(lambda n: s.freq[n], s)
    S["전체 누적빈도 하위"] = lambda s: top3(lambda n: -s.freq[n], s)
    S["장기 미출현(갭 최대)"] = lambda s: top3(lambda n: s.gap(n), s)
    S["직전회 번호(이월)"] = lambda s: top3(lambda n: -s.gap(n), s)
    S["평균주기 대비 지연"] = lambda s: top3(
        lambda n: s.gap(n) / (sum(s.gaps[n]) / len(s.gaps[n]) if s.gaps[n] else 7.5), s)
    S["평균주기 근접"] = lambda s: top3(
        lambda n: -abs(s.gap(n) - (sum(s.gaps[n]) / len(s.gaps[n]) if s.gaps[n] else 7.5)), s)

    def companion(s):
        last = s.hist[-1]
        return top3(lambda n: 0 if n in last else
                    sum(s.co[m][n] for m in last) / max(s.freq[n], 1), s)
    S["궁합수(직전회 동반)"] = companion

    def follow(s):
        last = s.hist[-1]; T = len(s.hist)
        return top3(lambda n: sum(s.follow[m][n] / max(s.follow_n[m], 1) for m in last)
                    / max(s.freq[n] / T, 1e-9), s)
    S["다음회차 동반(전이)"] = follow

    def neighbor(s):
        nb = Counter()
        for m in s.hist[-1]:
            for x in (m - 1, m + 1):
                if 1 <= x <= 45:
                    nb[x] += 1
        rc = s.recent(50)
        return top3(lambda n: nb[n] * 100 + rc[n], s)
    S["이웃수(±1)"] = neighbor

    def bonus_follow(s):
        b = s.bon[-1]; rc = s.recent(50)
        return top3(lambda n: (1000 if n == b else 0) + rc[n], s)
    S["전회 보너스+강세"] = bonus_follow
    return S


# 후보군 종류 — 서로 성격이 다른 대표 전략만 추림(이름: PPT 표기용)
SET_KINDS = [
    ("최근 강세", "최근10회 강세", "최근 10회에 많이 나온 번호"),
    ("장기 미출현", "장기 미출현(갭 최대)", "가장 오래 안 나온 번호"),
    ("주기 도래", "평균주기 근접", "평소 출현 간격만큼 쉬어 '나올 때'가 된 번호"),
    ("다음회 동반", "다음회차 동반(전이)", "직전 회차 번호 뒤에 자주 나온 번호"),
    ("궁합수", "궁합수(직전회 동반)", "직전 회차 번호와 같은 회차에 자주 나온 번호"),
    ("이웃수", "이웃수(±1)", "직전 회차 번호의 ±1"),
    ("누적 빈도", "전체 누적빈도 상위", "1회부터 가장 많이 나온 번호"),
]


def candidate_sets(k=5):
    """후보군 종류별 다음 회차 k개 + 워크포워드 성적.
    반환: (기준선, [(종류, 설명, [번호k], 전체적중, 전체회수, 최근100적중, 최근20적중)])"""
    global PICK_K
    old, PICK_K = PICK_K, k
    try:
        draws, bonus, _ = load()
        S = strategies()
        kinds = [(lab, S[key], desc) for lab, key, desc in SET_KINDS]
        hits = {lab: [] for lab, _, _ in kinds}
        st = State()
        for i, (d, b) in enumerate(zip(draws, bonus)):
            if i >= START - 1:
                for lab, f, _ in kinds:
                    hits[lab].append(1 if set(f(st)) & d else 0)
            st.add(d, b)
        out = []
        for lab, f, desc in kinds:
            v = hits[lab]
            out.append((lab, desc, sorted(f(st)), sum(v), len(v), sum(v[-100:]), sum(v[-20:])))
        return 1 - math.comb(45 - k, 6) / math.comb(45, 6), out
    finally:
        PICK_K = old


def wilson_z(hit, n):
    return (hit / n - BASE) / math.sqrt(BASE * (1 - BASE) / n)


def main():
    draws, bonus, nos = load()
    S = strategies()
    res = {k: [] for k in S}            # 회차별 적중여부(0/1)
    picks_last = {}
    st = State()
    idx_start = nos.index(START)
    for i, (d, b) in enumerate(zip(draws, bonus)):
        if i >= idx_start:
            for k, f in S.items():
                p = f(st)
                res[k].append(1 if set(p) & d else 0)
        st.add(d, b)
    for k, f in S.items():
        picks_last[k] = f(st)

    tested = nos[idx_start:]
    split_i = tested.index(SPLIT) + 1
    rng = random.Random(0)
    rnd = [1 if set(rng.sample(range(1, 46), 3)) & draws[idx_start + j] else 0
           for j in range(len(tested))]

    def rate(v):
        return sum(v) / len(v) if v else 0

    print(f"무작위 이론 기준선: {BASE*100:.2f}%  (3개 중 ≥1개 적중)")
    print(f"학습 {tested[0]}~{SPLIT} ({split_i}회) / 검증 {SPLIT+1}~{tested[-1]} ({len(tested)-split_i}회)\n")
    print(f"{'전략':<22}{'학습':>8}{'검증':>8}{'검증z':>7}{'최근20':>8}{'최근100':>8}   다음회 3수")
    rows = []
    for k, v in res.items():
        tr, te = v[:split_i], v[split_i:]
        rows.append((rate(tr), k, rate(te), wilson_z(sum(te), len(te)),
                     rate(v[-20:]), rate(v[-100:])))
    rows.sort(reverse=True)
    for tr, k, te, z, r20, r100 in rows:
        print(f"{k:<22}{tr*100:7.1f}%{te*100:7.1f}%{z:7.2f}{r20*100:7.0f}%{r100*100:7.0f}%   {picks_last[k]}")
    print(f"{'(무작위 샘플)':<22}{rate(rnd[:split_i])*100:7.1f}%{rate(rnd[split_i:])*100:7.1f}%")

    best = rows[0]
    print(f"\n▶ 학습구간 1위 전략: {best[1]}  학습 {best[0]*100:.1f}% → 검증 {best[2]*100:.1f}% "
          f"(기준 {BASE*100:.1f}%)")
    print(f"  (전략 {len(S)}개 중 최고를 고르면 학습 성적은 우연만으로도 기준보다 높게 나옴 — 검증치가 실제 기대값)")
    return res, tested, draws, nos, picks_last


if __name__ == "__main__":
    import sys
    if len(sys.argv) > 1 and sys.argv[1] == "sets":
        base, rows = candidate_sets(5)
        print(f"5개 후보군 종류별 (1개 이상 출현 · 무작위 기준 {base*100:.1f}%)")
        for lab, desc, nums, h, n, h100, h20 in rows:
            print(f"{lab:<8} {nums}  전체 {h}/{n} ({h/n*100:.1f}%)  최근100 {h100}%  최근20 {h20}/20")
    else:
        main()
