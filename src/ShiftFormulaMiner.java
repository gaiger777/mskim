import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * ± 공식 탐색기 — "4·14가 나온 회차마다, 그 회차와 앞 2개 회차의 어떤 자리 번호에 ±몇을 하면 다음 회차 당첨번호가 되나".
 *
 *  · 그룹  : 직전 회차 번호 2개씩 15쌍. 그룹의 자료 = 그 쌍이 함께 나온 과거의 모든 회차.
 *  · 공식  : (몇 회 전, 몇째 수 또는 보너스) ± 0~MAX_SHIFT = 번호 1개. 결과가 1~45를 벗어나면 쓰지 않는다.
 *            보너스는 계산 재료로만 쓰고 당첨번호로는 세지 않는다.
 *  · 공식 묶음: 그룹 자료의 TARGET(90%) 이상에서 '묶음 중 1개 이상'이 맞을 때까지 공식을 하나씩 더한다.
 *  · 후보 5개: 15개 그룹의 공식 묶음을 이번 회차에 적용해 가장 여러 그룹이 가리킨 번호.
 *
 *  · 공식 1개 방식(비교용): 그룹마다 가장 많이 맞은 공식 1개만 써서 고른 5개. 5게임에는 반영하지 않고 성적만 기록한다.
 *            과거 성적은 여섯 가지 방식 중 가장 좋은 것을 고른 값이라, SINGLE_FROM회부터의 성적을 따로 센다.
 *
 * 성적은 회차 t를 예측할 때 t-1회까지의 자료로만 공식을 다시 찾아서 START회부터 채점한다.
 *
 * 실행:  java -cp out/production/mskim LottoPatternAnalyzer shift
 */
public class ShiftFormulaMiner {

    static final int LAGS = 3, SRC = 7, MAX_SHIFT = 10, SHIFTS = 2 * MAX_SHIFT + 1;
    static final int FORMULAS = LAGS * SRC * SHIFTS;
    static final double TARGET = 0.90;
    static final int MAX_BUNDLE = 10;    // 묶음 크기 상한
    static final int MIN_SEEN = 8;       // 이보다 적게 나온 쌍은 공식을 찾지 않음
    static final int PICKS = 5, START = 301;
    static final int SINGLE_FROM = 1256; // 공식 1개 방식을 비교 대상으로 정한 뒤의 첫 회차(바꾸지 말 것)
    static final double P = 6.0 / 45.0;

    record Formula(int id, int number, int hit) {
        String text() {
            int lag = id / (SRC * SHIFTS), src = id / SHIFTS % SRC, sh = id % SHIFTS - MAX_SHIFT;
            return (lag == 0 ? "직전" : (lag + 1) + "회 전") + " " + (src == 6 ? "보너스" : (src + 1) + "째수")
                    + (sh < 0 ? "-" + -sh : "+" + sh);
        }
    }
    /** 그룹 하나의 결과: a·b가 seen번 나왔고, bundle이 그중 covered번에서 1개 이상 적중. */
    record Group(int a, int b, int seen, int covered, List<Formula> bundle) {
        Set<Integer> numbers() { return bundle.stream().map(Formula::number).collect(Collectors.toCollection(TreeSet::new)); }
        boolean reached() { return seen > 0 && covered >= TARGET * seen; }
    }

    private final int[][] src;           // 회차별 [번호6개, 보너스(없으면 0)]
    private final long[] win;            // 회차별 당첨번호 비트
    private final Map<Integer, List<Integer>> at = new HashMap<>(); // 쌍 → 다음 결과가 공개된 회차 위치

    private ShiftFormulaMiner(List<LottoPatternAnalyzer.LottoDraw> h) {
        src = new int[h.size()][]; win = new long[h.size()];
        for (int i = 0; i < src.length; i++) {
            src[i] = Arrays.copyOf(h.get(i).nums, SRC);
            src[i][6] = h.get(i).bonus;
            for (int n : h.get(i).nums) win[i] |= 1L << n;
        }
    }

    private void learn(int s) {          // s+1 결과 공개 → s의 15쌍을 자료에 추가
        if (s < LAGS - 1) return;
        for (int i = 0; i < 6; i++) for (int j = i + 1; j < 6; j++)
            at.computeIfAbsent(src[s][i] * 46 + src[s][j], k -> new ArrayList<>()).add(s);
    }

    // 공식 id를 회차 위치 s에 적용한 번호(쓸 수 없으면 0)
    private int apply(int id, int s) {
        int v = src[s - id / (SRC * SHIFTS)][id / SHIFTS % SRC];
        int n = v + id % SHIFTS - MAX_SHIFT;
        return v == 0 || n < 1 || n > 45 ? 0 : n;
    }

    // 공식별 '맞은 회차' 비트맵(자료의 k번째 회차 = k번째 비트)
    private long[] hitMasks(List<Integer> occ) {
        long[] m = new long[FORMULAS];
        for (int k = 0; k < occ.size(); k++)
            for (int id = 0; id < FORMULAS; id++) {
                int n = apply(id, occ.get(k));
                if (n > 0 && (win[occ.get(k) + 1] >> n & 1) == 1) m[id] |= 1L << k;
            }
        return m;
    }

    private Group group(int a, int b, int now) {
        List<Integer> occ = at.getOrDefault(a * 46 + b, List.of());
        if (occ.size() > 64) occ = occ.subList(occ.size() - 64, occ.size());
        if (occ.size() < MIN_SEEN) return new Group(a, b, occ.size(), 0, List.of());
        long[] m = hitMasks(occ);
        long done = 0;
        Set<Integer> used = new HashSet<>();
        List<Formula> bundle = new ArrayList<>();
        while (bundle.size() < MAX_BUNDLE && Long.bitCount(done) < TARGET * occ.size()) {
            int best = -1, gain = 0, total = 0;
            for (int id = 0; id < FORMULAS; id++) { // 새로 맞히는 회차가 많은 공식, 동점은 단독 적중이 많은 공식
                int g = Long.bitCount(m[id] & ~done), t = Long.bitCount(m[id]);
                if (g < gain || g == gain && t <= total) continue;
                int n = apply(id, now);
                if (n == 0 || used.contains(n)) continue;
                best = id; gain = g; total = t;
            }
            if (best < 0 || gain == 0) break;
            done |= m[best];
            used.add(apply(best, now));
            bundle.add(new Formula(best, apply(best, now), total));
        }
        return new Group(a, b, occ.size(), Long.bitCount(done), bundle);
    }

    private List<Group> groups(int s) {
        List<Group> g = new ArrayList<>();
        for (int i = 0; i < 6; i++) for (int j = i + 1; j < 6; j++) g.add(group(src[s][i], src[s][j], s));
        return g;
    }

    // 가리킨 그룹 수 → 공식 적중률 합 → 번호 순
    private static List<Integer> vote(List<Group> gs) {
        double[] v = new double[46];
        for (Group g : gs) for (Formula f : g.bundle()) v[f.number()] += 1 + 0.001 * f.hit() / g.seen();
        return IntStream.rangeClosed(1, 45).boxed()
                .sorted(Comparator.<Integer>comparingDouble(n -> -v[n]).thenComparingInt(n -> n)).limit(PICKS).toList();
    }

    // 공식 1개 방식: 묶음의 첫 공식(단독 적중이 가장 많은 공식)만 남겨 같은 방법으로 고른다
    private static List<Integer> voteSingle(List<Group> gs) {
        return vote(gs.stream().map(g -> new Group(g.a(), g.b(), g.seen(), g.covered(),
                g.bundle().subList(0, Math.min(1, g.bundle().size())))).toList());
    }

    /** 그룹 하나에 공식 1개를 적용한 과거 사례 전부: rows = {쌍이 나온 회차, 공식이 가리킨 번호(1~45 밖이면 0), 다음 회차 적중 1/0}. */
    record Cases(int a, int b, List<int[]> rows) {
        long hits() { return rows.stream().filter(x -> x[2] == 1).count(); }
    }

    /** 15그룹의 맞은 횟수를 합쳐 가장 많이 맞은 공식 1개와 그 사례 전부(화면 표시용, 후보 선정에는 쓰지 않음). */
    private void pooled(Result r, List<LottoPatternAnalyzer.LottoDraw> h) {
        int now = h.size() - 1, best = -1, top = -1;
        List<List<Integer>> occ = new ArrayList<>();
        for (Group g : r.groups) occ.add(at.getOrDefault(g.a() * 46 + g.b(), List.of()));
        for (int id = 0; id < FORMULAS; id++) {
            if (apply(id, now) == 0) continue;
            int t = 0;
            for (List<Integer> o : occ) for (int s : o) t += hit(id, s);
            if (t > top) { top = t; best = id; }
        }
        if (best < 0) return;
        r.pool = new Formula(best, apply(best, now), top);
        r.cases = new ArrayList<>();
        Set<Integer> once = new TreeSet<>();
        for (int i = 0; i < occ.size(); i++) {
            List<int[]> rows = new ArrayList<>();
            for (int s : occ.get(i)) { once.add(s); rows.add(new int[]{h.get(s).drawNo, apply(best, s), hit(best, s)}); }
            r.cases.add(new Cases(r.groups.get(i).a(), r.groups.get(i).b(), rows));
        }
        r.onceN = once.size();
        for (int s : once) r.onceHit += hit(best, s);
        for (int s = LAGS - 1; s < now; s++) if (apply(best, s) > 0) { r.everyN++; r.everyHit += hit(best, s); }
    }

    private int hit(int id, int s) {
        int n = apply(id, s);
        return n > 0 && (win[s + 1] >> n & 1) == 1 ? 1 : 0;
    }

    static final class Result {
        Formula pool; List<Cases> cases; int onceN, onceHit, everyN, everyHit; // 합산 1위 공식 / 회차 중복 제거 / 모든 회차에 적용
        int sAny, s100, s20, newN, newAny, newSingle;  // 공식 1개 방식 성적 + SINGLE_FROM회부터 두 방식의 성적
        int base, n, any, top, hits, r100, r20;        // 후보 5개 성적
        int gN, gHit; double gExpect, gVar, gFit;      // 공식 묶음 성적: 채점 수, 적중, 무작위 기대, 분산, 찾을 때 적중률 합
        int pairs, single90; double bestSingle; String bestText;
        List<Group> groups; List<Integer> picks, single;
        double z() { return (hits - n * PICKS * P) / Math.sqrt(n * PICKS * P * (1 - P) * (45 - PICKS) / 44.0); }
        double gz() { return (gHit - gExpect) / Math.sqrt(gVar); }
    }

    static Result mine(List<LottoPatternAnalyzer.LottoDraw> h) {
        int last = h.size() - 1;
        if (last < LAGS) return null;
        ShiftFormulaMiner f = new ShiftFormulaMiner(h);
        Result r = new Result();
        for (int s = 0; s < last; s++) {
            if (h.get(s + 1).drawNo >= START) {
                List<Group> gs = f.groups(s);
                long w = f.win[s + 1];
                for (Group g : gs) {
                    if (!g.reached()) continue;
                    double p = LottoPatternAnalyzer.coverProbability(g.numbers().size());
                    r.gN++; r.gExpect += p; r.gVar += p * (1 - p); r.gFit += (double) g.covered() / g.seen();
                    if (g.numbers().stream().anyMatch(n -> (w >> n & 1) == 1)) r.gHit++;
                }
                List<Integer> p = vote(gs);
                int hit = (int) p.stream().filter(n -> (w >> n & 1) == 1).count();
                r.n++; r.hits += hit;
                if ((w >> p.get(0) & 1) == 1) r.top++;
                boolean one = voteSingle(gs).stream().anyMatch(n -> (w >> n & 1) == 1);
                if (one) { r.sAny++; if (s + 1 > last - 100) r.s100++; if (s + 1 > last - 20) r.s20++; }
                if (h.get(s + 1).drawNo >= SINGLE_FROM) { r.newN++; if (hit > 0) r.newAny++; if (one) r.newSingle++; }
                if (hit > 0) { r.any++; if (s + 1 > last - 100) r.r100++; if (s + 1 > last - 20) r.r20++; }
            }
            f.learn(s);
        }
        r.base = h.get(last).drawNo;
        r.groups = f.groups(last);
        r.picks = vote(r.groups);
        r.single = voteSingle(r.groups);
        f.pooled(r, h);
        for (Map.Entry<Integer, List<Integer>> e : f.at.entrySet()) { // 1회부터 나온 모든 쌍에서 공식 1개의 최고 적중률
            List<Integer> occ = e.getValue();
            if (occ.size() < MIN_SEEN || occ.size() > 64) continue;
            r.pairs++;
            long[] m = f.hitMasks(occ);
            double top = 0;
            for (int id = 0; id < FORMULAS; id++) {
                double q = (double) Long.bitCount(m[id]) / occ.size();
                top = Math.max(top, q);
                if (q > r.bestSingle) {
                    r.bestSingle = q;
                    r.bestText = String.format("%d·%d → %s (%d번 중 %d번)", e.getKey() / 46, e.getKey() % 46,
                            new Formula(id, 0, 0).text(), occ.size(), Long.bitCount(m[id]));
                }
            }
            if (top >= TARGET) r.single90++;
        }
        return r;
    }

    /** make_lotto_ppt.py가 파싱하는 출력. */
    static void print(Result r) {
        System.out.println("==========================================================");
        System.out.printf("   ± 공식 탐색 (1~%d회 전체, 직전 3개 회차+보너스) → %d회차 적용\n", r.base, r.base + 1);
        System.out.println("==========================================================");
        System.out.println("구분 | 그룹 | 나온 횟수 | 공식 중 1개라도 맞은 횟수 | 공식=이번 번호(단독 적중)");
        for (Group g : r.groups)
            System.out.printf("공식그룹 | %d·%d | %d | %d | %s\n", g.a(), g.b(), g.seen(), g.covered(),
                    g.bundle().isEmpty() ? "-" : g.bundle().stream()
                            .map(x -> x.text() + "=" + x.number() + "(" + x.hit() + ")").collect(Collectors.joining(", ")));
        System.out.println("----------------------------------------------------------");
        for (int n : r.picks)
            System.out.printf("공식후보 | %d | %d | %s\n", n, r.groups.stream().filter(g -> g.numbers().contains(n)).count(),
                    r.groups.stream().filter(g -> g.numbers().contains(n)).map(g -> g.a() + "·" + g.b()).collect(Collectors.joining(", ")));
        System.out.printf("공식성적 | %d/%d | %d/%d | %d/100 | %d/20 | %+.2f\n", r.top, r.n, r.any, r.n, r.r100, r.r20, r.z());
        System.out.printf("공식묶음성적 | 찾을 때 %.1f%% | 다음 회차 실제 %.1f%% | 무작위 %.1f%% | %d | %+.2f\n",
                100 * r.gFit / r.gN, 100.0 * r.gHit / r.gN, 100 * r.gExpect / r.gN, r.gN, r.gz());
        System.out.printf("공식단독 | %d | %d | %.1f%% | %s\n", r.pairs, r.single90, r.bestSingle * 100, r.bestText);
        System.out.printf("공식한개 | %s | %d/%d | %d/100 | %d/20 | %d회부터 %d/%d | 현재 방식 %d/%d\n",
                r.single.stream().sorted().map(String::valueOf).collect(Collectors.joining(", ")),
                r.sAny, r.n, r.s100, r.s20, SINGLE_FROM, r.newSingle, r.newN, r.newAny, r.newN);
        if (r.pool != null) {
            System.out.printf("공식합산 | %s | %d | %d/%d | %d/%d | %d/%d\n", r.pool.text(), r.pool.number(), r.pool.hit(),
                    r.cases.stream().mapToInt(c -> c.rows().size()).sum(), r.onceHit, r.onceN, r.everyHit, r.everyN);
            for (Cases c : r.cases)
                System.out.printf("공식사례 | %d·%d | %d/%d | %s\n", c.a(), c.b(), c.hits(), c.rows().size(), c.rows().stream()
                        .map(x -> x[0] + "→" + (x[1] == 0 ? "-" : x[1]) + (x[2] == 1 ? "*" : "")).collect(Collectors.joining(" ")));
            System.out.println("※ 공식합산 = 15그룹을 합쳐 가장 많이 맞은 공식 1개 | 이번 번호 | 합계 | 같은 회차 한 번씩만 | 모든 회차에 적용. 사례 = 쌍이 나온 회차→공식 번호, *는 다음 회차 당첨.");
        }
        System.out.println("※ 공식한개 = 그룹마다 공식 1개만 쓴 비교용 5개 | 5개 중 1개↑ | 최근 100회 | 최근 20회 | 비교를 시작한 뒤의 성적. 5게임에는 반영하지 않음.");
        System.out.println("※ 공식성적 = 1순위 번호 | 5개 중 1개↑ | 최근 100회 | 최근 20회 | z. 매 회차 그 전 자료로만 공식을 다시 찾아 채점.");
        System.out.println("==========================================================");
    }
}
