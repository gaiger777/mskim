import java.util.*;
import java.util.stream.Collectors;

/**
 * 동반 패턴 탐색기 — "이 번호들이 함께 나온 다음 회차에는 어떤 번호가 나왔나"를 1회부터 전부 센다.
 *
 *  · 2수 규칙    : 직전 회차 6개로 만드는 15쌍. 예) 4·14가 함께 나온 모든 회차의 '다음 회차' 번호.
 *  · 4회차 흐름  : 최근 4개 회차에 걸친 2수. 예) 2회 전 24 + 직전 14 → 다음 회차 번호.
 *  · 최근 4번 공통: 각 쌍이 마지막으로 나온 4번의 다음 회차에 공통으로 나온 번호.
 *
 * 새 회차가 들어올 때마다 처음부터 다시 세므로 규칙은 매 회차 갱신된다.
 * 성적은 회차 t를 예측할 때 t-1회까지만 세는 방식(워크포워드)으로 START회부터 채점하며,
 * 이번에 쓸 방식도 직전 RECENT회 성적으로만 고른다(미래 정보 없음).
 *
 * 실행:  java -cp out/production/mskim LottoPatternAnalyzer follow
 */
public class FollowPatternMiner {

    static final int PICKS = 5;          // 방식마다 고르는 번호 수(필출 후보 수와 동일)
    static final int LAGS = 4;           // 함께 보는 최근 회차 수
    static final int MIN_SEEN = 8;       // 이보다 적게 나온 조합은 '최강 규칙'으로 쓰지 않음
    static final int START = 301;        // 채점 시작 회차(앞 300회는 준비 구간)
    static final int RECENT = 100;       // 방식 선택에 쓰는 직전 회차 수
    static final double PASS_Z = 2.33;   // 방식 5개를 동시에 보므로 5%/5 = 1% 단측 기준
    static final double P = 6.0 / 45.0;
    static final String[] METHODS = {"2수 합산", "2수 최강", "4회차 합산", "4회차 최강", "최근 4번 공통"};

    /** 번호 하나를 고른 근거 규칙: text 조합이 seen번 나왔고 그 다음 회차에 number가 hit번 나옴. */
    record Rule(int number, String text, int seen, int hit) {}
    /** 방식별 성적. */
    record Record(String name, List<Integer> picks, int n, int anyHit, int topHit, int hits,
                  int recentAny, int recentN, int any20) {
        double z() { // 5개 중 적중 수(초기하 분포)의 z
            double var = PICKS * P * (1 - P) * (45 - PICKS) / 44.0;
            return n == 0 ? 0 : (hits - n * PICKS * P) / Math.sqrt(n * var);
        }
    }
    static final class Result {
        int base, chosen;
        List<Record> records = new ArrayList<>();
        Record live;                                   // '매번 직전 성적 1위 방식을 고른' 실제 운용 성적
        List<Rule> rules = new ArrayList<>();          // 선택된 5개 번호의 근거
        List<String> pairLines = new ArrayList<>();    // 직전 회차 15쌍별 다음 회차 최다 번호
        List<Integer> picks() { return records.get(chosen).picks(); }
        boolean passed() { return records.get(chosen).z() >= PASS_Z; }
    }

    // 항목 = (몇 회 전, 번호) → 0~179
    private static final int ITEMS = LAGS * 45;
    private final int[][] draws;
    private final int[][] seen = new int[ITEMS][ITEMS];
    private final short[][][] follow = new short[ITEMS][ITEMS][];
    private final Map<Integer, List<Integer>> pairDraws = new HashMap<>(); // 2수 → 나온 회차 위치
    private final Map<Integer, Double> tailCache = new HashMap<>();

    private FollowPatternMiner(List<LottoPatternAnalyzer.LottoDraw> h) {
        draws = h.stream().map(d -> d.nums).toArray(int[][]::new);
    }

    // 위치 s를 '직전 회차'로 볼 때 최근 4개 회차의 항목들(오름차순)
    private int[] itemsAt(int s) {
        int lags = Math.min(LAGS, s + 1);              // 맨 앞 회차들은 있는 만큼만
        int[] it = new int[lags * 6];
        for (int l = 0, k = 0; l < lags; l++) for (int n : draws[s - l]) it[k++] = l * 45 + n - 1;
        return it;
    }

    // s+1번째 결과가 공개된 뒤 규칙 집계에 반영
    private void learn(int s) {
        int[] it = itemsAt(s);
        for (int i = 0; i < it.length; i++)
            for (int j = i + 1; j < it.length; j++) {
                int a = it[i], b = it[j];
                seen[a][b]++;
                if (follow[a][b] == null) follow[a][b] = new short[46];
                for (int n : draws[s + 1]) follow[a][b][n]++;
                if (b < 45) pairDraws.computeIfAbsent(a * 45 + b, k -> new ArrayList<>()).add(s);
            }
    }

    // c번 중 h번 이상이 우연히 나올 확률의 -log10 (클수록 드문 일)
    private double strength(int c, int h) {
        return tailCache.computeIfAbsent(c * 1000 + h, k -> {
            double term = Math.pow(1 - P, c), below = 0;
            for (int i = 0; i < h; i++) { below += term; term *= (double) (c - i) / (i + 1) * P / (1 - P); }
            return -Math.log10(Math.max(1e-12, 1 - below));
        });
    }

    private static String itemText(int item) {
        int lag = item / 45;
        return (lag == 0 ? "직전 " : (lag + 1) + "회 전 ") + (item % 45 + 1);
    }

    // 위치 s까지 공개된 상태에서 방식 m의 상위 번호와 근거
    private List<Rule> predict(int s, int m) {
        int[] it = itemsAt(s);
        double[] sum = new double[46], best = new double[46];
        double var = 0;
        Rule[] why = new Rule[46];
        for (int i = 0; i < it.length; i++)
            for (int j = i + 1; j < it.length; j++) {
                int a = it[i], b = it[j];
                boolean pair = b < 45;                        // 둘 다 직전 회차
                if (pair != (m == 0 || m == 1 || m == 4)) continue;
                int c; int[] f = new int[46];
                if (m == 4) {
                    List<Integer> at = pairDraws.getOrDefault(a * 45 + b, List.of());
                    c = Math.min(4, at.size());
                    for (int x : at.subList(at.size() - c, at.size())) for (int n : draws[x + 1]) f[n]++;
                } else {
                    c = seen[a][b];
                    if (follow[a][b] != null) for (int n = 1; n <= 45; n++) f[n] = follow[a][b][n];
                }
                if (c == 0) continue;
                var += c * P * (1 - P);
                for (int n = 1; n <= 45; n++) {
                    sum[n] += f[n] - c * P;
                    double v = (m == 4 || c >= MIN_SEEN) ? strength(c, f[n]) : 0;
                    if (why[n] == null || v > best[n]) {
                        best[n] = v;
                        String t = pair ? (a + 1) + "·" + (b + 1) : itemText(a) + " + " + itemText(b);
                        why[n] = new Rule(n, t, c, f[n]);
                    }
                }
            }
        boolean useSum = m == 0 || m == 2;
        double sd = Math.sqrt(Math.max(var, 1));
        List<Integer> order = new ArrayList<>();
        for (int n = 1; n <= 45; n++) order.add(n);
        // 최강 방식의 동점은 합산 점수로 가른다
        order.sort(Comparator.<Integer>comparingDouble(n -> useSum ? -sum[n] / sd : -best[n])
                .thenComparingDouble(n -> -sum[n]).thenComparingInt(n -> n));
        return order.subList(0, PICKS).stream()
                .map(n -> why[n] != null ? why[n] : new Rule(n, "-", 0, 0)).collect(Collectors.toList());
    }

    private static Record record(String name, List<Integer> picks, List<int[]> log) {
        int any = 0, top = 0, hits = 0, r = 0, r20 = 0, n = log.size();
        for (int i = 0; i < n; i++) {
            int[] x = log.get(i);
            hits += x[0]; top += x[1];
            if (x[0] > 0) { any++; if (i >= n - RECENT) r++; if (i >= n - 20) r20++; }
        }
        return new Record(name, picks, n, any, top, hits, r, Math.min(RECENT, n), r20);
    }

    // 직전 RECENT회 적중 수가 가장 많은 방식(동점은 앞 번호)
    private static int bestMethod(List<List<int[]>> logs) {
        int best = 0, bestHits = -1;
        for (int m = 0; m < logs.size(); m++) {
            List<int[]> g = logs.get(m);
            int h = g.subList(Math.max(0, g.size() - RECENT), g.size()).stream().mapToInt(x -> x[0]).sum();
            if (h > bestHits) { bestHits = h; best = m; }
        }
        return best;
    }

    static Result mine(List<LottoPatternAnalyzer.LottoDraw> history) {
        FollowPatternMiner f = new FollowPatternMiner(history);
        int last = history.size() - 1;
        if (last < LAGS) return null;
        List<List<int[]>> logs = new ArrayList<>();
        for (int m = 0; m < METHODS.length; m++) logs.add(new ArrayList<>());
        List<int[]> live = new ArrayList<>();
        for (int s = 0; s < last; s++) {       // s까지 보고 s+1을 예측 → 채점 → 집계 반영
            if (history.get(s + 1).drawNo >= START) {
                Set<Integer> win = history.get(s + 1).getWinningNumbers();
                int use = bestMethod(logs);
                for (int m = 0; m < METHODS.length; m++) {
                    List<Rule> p = f.predict(s, m);
                    int hit = (int) p.stream().filter(r -> win.contains(r.number())).count();
                    int[] x = {hit, win.contains(p.get(0).number()) ? 1 : 0};
                    logs.get(m).add(x);
                    if (m == use) live.add(x);
                }
            }
            f.learn(s);
        }
        Result r = new Result();
        r.base = history.get(last).drawNo;
        r.chosen = bestMethod(logs);
        for (int m = 0; m < METHODS.length; m++) {
            List<Rule> p = f.predict(last, m);
            r.records.add(record(METHODS[m], p.stream().map(Rule::number).toList(), logs.get(m)));
            if (m == r.chosen) r.rules = p;
        }
        r.live = record("실제 운용", r.picks(), live);
        int[] d = f.draws[last];
        for (int i = 0; i < 6; i++)
            for (int j = i + 1; j < 6; j++) {
                int a = d[i] - 1, b = d[j] - 1;
                short[] fo = f.follow[a][b];
                String top = fo == null ? "-" : java.util.stream.IntStream.rangeClosed(1, 45).boxed()
                        .sorted(Comparator.<Integer>comparingInt(n -> -fo[n]).thenComparingInt(n -> n))
                        .limit(3).map(n -> n + "(" + fo[n] + "번)").collect(Collectors.joining(", "));
                r.pairLines.add(String.format("동반쌍 | %d·%d | %d | %s", d[i], d[j], f.seen[a][b], top));
            }
        return r;
    }

    private static void printRecord(String tag, Record x) {
        System.out.printf("%s | %s | %s | %d/%d | %d/%d | %d/%d | %d/%d | %+.2f\n", tag, x.name(),
                x.picks().stream().map(String::valueOf).collect(Collectors.joining(",")),
                x.topHit(), x.n(), x.anyHit(), x.n(), x.recentAny(), x.recentN(), x.any20(), Math.min(20, x.n()), x.z());
    }

    /** make_lotto_ppt.py가 파싱하는 출력. */
    static void print(Result r) {
        System.out.println("==========================================================");
        System.out.printf("   동반 패턴 탐색 (1~%d회 전체) → %d회차 적용\n", r.base, r.base + 1);
        System.out.println("==========================================================");
        System.out.println("구분 | 함께 나온 번호 | 나온 횟수 | 다음 회차에 많이 나온 번호");
        r.pairLines.forEach(System.out::println);
        System.out.println("----------------------------------------------------------");
        System.out.printf("구분 | 방식 | 번호 5개 | 1순위 적중 | 1개↑ 적중(%d회~) | 최근 %d회 | 최근 20회 | z\n", START, RECENT);
        for (Record x : r.records) printRecord("동반방식", x);
        printRecord("동반운용", r.live);
        System.out.printf("동반선택 | %s | %s\n", METHODS[r.chosen], r.passed() ? "검증 통과" : "검증 안 됨");
        for (Rule x : r.rules)
            System.out.printf("동반규칙 | %d | %s | %d | %d\n", x.number(), x.text(), x.seen(), x.hit());
        System.out.printf("※ 무작위 기준: 1순위 1개 %.1f%% · 5개 중 1개↑ %.1f%%. z가 %.2f 이상이어야 '검증 통과'.\n",
                P * 100, LottoPatternAnalyzer.coverProbability(PICKS) * 100, PASS_Z);
        System.out.println("==========================================================");
    }
}
