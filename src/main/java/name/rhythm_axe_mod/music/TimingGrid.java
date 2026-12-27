package name.rhythm_axe_mod.music;

import java.util.ArrayList;
import java.util.List;

/** 每段只读当前点的相对时长参数。下一点仅提供整数刻边界。 */
public final class TimingGrid {
    public record Point(int tick, double bpm, int tpb, double remainder, int extra, int tail, double duration) {
        public double step() { return 60000 / (bpm * tpb); }
        public static Point plain(int tick, double bpm, int tpb) {
            return new Point(tick, bpm, tpb, 0, 0, 0, 0);
        }

        // 旧锚点和导入器都在此把区间长度分解成 N、x、y。保留旧坐标及参与补偿的总刻数。
        public Point split(int length, double ms, int count, boolean free) {
            double m = step();
            int whole = (int)Math.floor(ms / m + 1e-10);
            double x = ms - whole * m;
            int y = length - whole;
            if (Math.abs(x) < 1e-7 && y == 0 && !free) return plain(tick,bpm,tpb);
            if (free || !(x > 1 && x < m) || y < 0 || y > 1)
                return new Point(tick,bpm,tpb,0,0,0,ms);
            return new Point(tick,bpm,tpb,x,y,Math.clamp(count-y,1-y,whole),0);
        }
    }
    /** 从实际起点出发。容差只在导入时使用，手动锚点即使恰好接续也保留。 */
    public record Span(Point point, int ticks, double duration, boolean anchored) {}
    public static Span fit(Point start, double ms, int policy, double tolerance, int rounding) {
        double step = start.step();
        if (!(step >= 1 && step <= 1000 && ms > 0 && ms / step < Integer.MAX_VALUE))
            throw new IllegalArgumentException("时间点顺序或刻时长无效，起始刻 " + start.tick());
        int nearest = Math.max(1, (int)Math.round(ms / step));
        if (Math.abs(ms - nearest * step) <= tolerance + 1e-8)
            return new Span(start, nearest, nearest * step, false);
        int whole = (int)Math.floor(ms / step + 1e-10);
        double x = ms - whole * step;
        int length = nearest;
        if (rounding >= 0 && x > 1) length = Math.max(1, whole + rounding);
        else if (policy == 0 && x > 1) length = whole + 1;
        int tail = Math.min(whole, policy < 0 ? 4 : policy);
        var point = start.split(length, ms, tail + length - whole, policy == -1);
        return new Span(point, length, ms, true);
    }

    private record Run(int tick, double ms, double step) {}
    private final List<Run> runs = new ArrayList<>();
    private boolean corrected;

    public TimingGrid(List<Point> points) {
        if (points.isEmpty() || points.getFirst().tick != 0) throw new IllegalArgumentException("缺少第 0 刻");
        double ms = 0;
        for (int i = 0; i < points.size(); i++) {
            Point p = points.get(i);
            double step = p.step();
            if (!Double.isFinite(step) || step <= 0 || p.tpb <= 0)
                throw new IllegalArgumentException("无效的节拍参数，刻 " + p.tick);
            if (i + 1 == points.size()) {
                runs.add(new Run(p.tick, ms, step));
                break;
            }
            int length = points.get(i+1).tick - p.tick;
            if (length == 0) continue;
            if (length < 0) throw new IllegalArgumentException("时间点顺序错误，刻 " + p.tick);
            if (p.duration > 0) {
                addTail(p.tick, ms, p.duration / length);
                ms += p.duration;
                continue;
            }
            if (p.remainder == 0) {
                runs.add(new Run(p.tick, ms, step));
                ms += length * step;
                continue;
            }
            int y = p.tail == 0 ? 1 : p.extra;
            int n = length - y;
            if (!(p.remainder > 1 && p.remainder < step) || y < 0 || y > 1 || p.tail < 0 || p.tail > n)
                throw new IllegalArgumentException("余数或补偿刻数越界，刻 " + p.tick);
            int normal = n - p.tail;
            if (normal > 0) runs.add(new Run(p.tick, ms, step));
            addTail(p.tick + normal, ms + normal * step, (p.tail * step + p.remainder) / (p.tail + y));
            ms += n * step + p.remainder;
        }
    }

    private void addTail(int tick, double ms, double step) {
        if (!(step >= 1 && step <= 1000)) throw new IllegalArgumentException("刻时长越界，刻 " + tick);
        corrected = true;
        runs.add(new Run(tick, ms, step));
    }

    public boolean corrected() { return corrected; }

    private Run find(double key, boolean millis) {
        int lo = 0, hi = runs.size();
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            Run r = runs.get(mid);
            if ((millis ? r.ms : r.tick) <= key) lo = mid;
            else hi = mid;
        }
        return runs.get(lo);
    }

    public double mspt(int tick) { return find(tick, false).step; }
    public double millis(double tick) {
        Run r = find(tick, false);
        return r.ms + (tick - r.tick) * r.step;
    }
    public double tick(double ms) {
        Run r = find(ms, true);
        return r.tick + (ms - r.ms) / r.step;
    }
}
