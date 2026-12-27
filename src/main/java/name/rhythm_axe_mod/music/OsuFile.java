package name.rhythm_axe_mod.music;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** 仅读取用户指定的本地谱面，压缩包内的名称绝不作为输出路径。 */
public record OsuFile(Path source, String entry, String title, String roman, String artist,
                      String creator, String difficulty, String audio, int preview, List<Red> lines) {
    public record Red(double ms, double beat, int meter, boolean skip) {
        public double bpm() {
            double value = 60000 / beat;
            // 仅消除毫秒倒数换算产生的整数尾差，保留真实的小数 BPM。
            double rounded = Math.rint(value);
            return Math.abs(value-rounded) < 1e-9 ? rounded : value;
        }
    }
    public record Segment(int tick, Red red, int tpb, TimingGrid.Point point, boolean anchored, double actualMs, int policy) {}
    public record Chart(int offset, List<Segment> segments, TimingGrid grid) {}
    private static final int TEXT_LIMIT = 16 << 20;

    private static byte[] read(InputStream in, int limit) throws IOException {
        try (in) {
            byte[] bytes = in.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("文件超出大小限制");
            return bytes;
        }
    }

    public static List<OsuFile> open(Path source) throws IOException {
        String name = source.toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".osu"))
            return List.of(parse(source, "", read(Files.newInputStream(source), TEXT_LIMIT)));
        if (!name.endsWith(".osz")) throw new IOException("请选择 .osu 或 .osz");
        var result = new ArrayList<OsuFile>();
        try (ZipFile zip = new ZipFile(source.toFile())) {
            long remaining = 64L << 20;
            for (ZipEntry e : zip.stream().filter(x -> x.getName().toLowerCase(Locale.ROOT).endsWith(".osu")).toList()) {
                if (result.size() >= 128) throw new IOException("难度数量过多");
                byte[] bytes = read(zip.getInputStream(e), (int)Math.min(TEXT_LIMIT, remaining));
                remaining -= bytes.length;
                result.add(parse(source, e.getName(), bytes));
            }
        }
        if (result.isEmpty()) throw new IOException("压缩包里没有 .osu");
        return result;
    }

    private static OsuFile parse(Path source, String entry, byte[] data) throws IOException {
        String section = "";
        var meta = new HashMap<String,String>();
        var red = new TreeMap<Double, Red>();
        int preview = -1;
        for (String raw : new String(data, StandardCharsets.UTF_8).split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("//")) continue;
            if (line.startsWith("[")) { section = line; continue; }
            if (section.equals("[General]") || section.equals("[Metadata]")) {
                int i = line.indexOf(':');
                if (i > 0 && !line.substring(i + 1).isBlank())
                    meta.put(line.substring(0, i).strip(), line.substring(i + 1).strip());
            } else if (section.equals("[TimingPoints]")) {
                String[] a = line.split(",");
                if (a.length < 2) throw new IOException("时间点字段不完整");
                double ms = Double.parseDouble(a[0]), beat = Double.parseDouble(a[1]);
                if (a.length > 6 ? Integer.parseInt(a[6].strip()) == 0 : beat < 0) continue;
                int meter = a.length > 2 ? Integer.parseInt(a[2].strip()) : 4;
                boolean skip = a.length > 7 && (Integer.parseInt(a[7].strip()) & 8) != 0;
                if (!(Math.abs(ms) < 100_000_000 && beat >= 1 && beat <= 60000 && meter > 0 && meter <= 256))
                    throw new IOException("时间点参数越界 " + line);
                red.put(ms, new Red(ms, beat, meter, skip));
                if (red.size() > 10000) throw new IOException("时间点过多");
            }
        }
        if (red.isEmpty()) throw new IOException("没有可用的红线");
        String roman = meta.getOrDefault("Title", "");
        preview = Integer.parseInt(meta.getOrDefault("PreviewTime", "-1"));
        return new OsuFile(source, entry, meta.getOrDefault("TitleUnicode", roman), roman,
                meta.getOrDefault("ArtistUnicode", meta.getOrDefault("Artist", "")),
                meta.getOrDefault("Creator", ""), meta.getOrDefault("Version", entry),
                meta.getOrDefault("AudioFilename", ""), preview, List.copyOf(red.values()));
    }

    public String id() {
        return roman.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
    }

    public byte[] audioBytes() throws IOException {
        String relative = audio.replace('\\','/');
        if (relative.isBlank() || relative.startsWith("/") || relative.contains(":")
                || Arrays.asList(relative.split("/")).contains("..")
                || !relative.toLowerCase(Locale.ROOT).matches(".*\\.(mp3|ogg|wav|flac|m4a|opus)"))
            throw new IOException("不支持的音频名称 " + audio);
        if (entry.isEmpty()) {
            Path parent = source.toRealPath().getParent();
            Path file = parent.resolve(relative).toRealPath();
            if (!file.startsWith(parent)) throw new IOException("音频超出谱面目录");
            return read(Files.newInputStream(file), 128 << 20);
        }
        String path = entry.substring(0, entry.lastIndexOf('/') + 1) + relative;
        try (ZipFile zip = new ZipFile(source.toFile())) {
            ZipEntry item = zip.stream().filter(e -> e.getName().equalsIgnoreCase(path)).findFirst()
                    .orElseThrow(() -> new IOException("找不到音频 " + audio));
            return read(zip.getInputStream(item), 128 << 20);
        }
    }

    public record Speed(int min, int ideal, int max, int warning, int penalty) {
        public static final Speed DEFAULT = new Speed(18,24,32,40,4);
        public Speed {
            if (min<1 || min>ideal || ideal>max || max>warning || warning>1000)
                throw new IllegalArgumentException("每秒刻数应满足 1 ≤ 最低 ≤ 目标 ≤ 最高 ≤ 警戒 ≤ 1000");
            if (penalty<0 || penalty>1000) throw new IllegalArgumentException("少用每拍 6 刻的强度可填 0～1000");
        }

        public int band(double tps) {
            if (tps > warning + 1e-8) return 2;
            return tps < min - 1e-8 || tps > max + 1e-8 ? 1 : 0;
        }

        // 先比较速度区间，再比较分数。兼容性取决于折回原拍后实际可用的网格。
        public int recommend(double beat, boolean normalize) {
            if (!(beat>0 && Double.isFinite(beat))) throw new IllegalArgumentException("每拍时长无效");
            double scale = 1;
            if (normalize) {
                while (beat / scale > 500 + 1e-8) scale *= 2;
                while (beat / scale <= 250 + 1e-8) scale /= 2;
            }
            int best = 0, bestBand = Integer.MAX_VALUE;
            double bestScore = Double.POSITIVE_INFINITY;
            for (int grid : new int[]{12,8,6}) {
                double raw = grid * scale;
                if (raw != Math.rint(raw) || raw < 1 || raw > 256 || beat / raw < 1 || beat / raw > 1000)
                    continue;
                double tps = 1000.0 * raw / beat;
                int rank = band(tps);
                double score = Math.abs(tps - ideal) + (raw == 6 ? penalty : 0);
                if (rank < bestBand || (rank == bestBand && score < bestScore - 1e-8)) {
                    best = (int)raw;
                    bestScore = score;
                    bestBand = rank;
                }
            }
            if (best == 0) throw new IllegalArgumentException("无法折算为整数 TPB，请手动填写每拍刻数");
            return best;
        }
    }

    /** 预览行号从引子 0 开始，不绑定重算后会变化的游戏刻。 */
    public Set<Integer> sameBpm(Set<Integer> selected) {
        var rates = new HashSet<Long>();
        for (int i : selected) rates.add(Math.round(60000000.0 / lines.get(Math.max(0,i-1)).beat));
        var result = new HashSet<Integer>();
        for (int i=0;i<=lines.size();i++)
            if (rates.contains(Math.round(60000000.0 / lines.get(Math.max(0,i-1)).beat))) result.add(i);
        return result;
    }

    public Chart chart(int fixed, Speed speed, boolean normalize, int compensation, double tolerance,
                       Map<Integer,Integer> overrides) {
        if (fixed < 0 || fixed > 256 || compensation < -2 || compensation > 1000000
                || !(tolerance >= 0 && tolerance <= 100))
            throw new IllegalArgumentException("请检查每拍刻数、时间补偿和允许误差");
        for (var entry : overrides.entrySet())
            if (entry.getKey()<0 || entry.getKey()>lines.size() || entry.getValue()<0 || entry.getValue()>256)
                throw new IllegalArgumentException("区间或 TPB 越界");
        var rows = new ArrayList<Segment>();
        var points = new ArrayList<TimingGrid.Point>();
        Red first = lines.getFirst();
        int offset = Math.max(0, (int)Math.ceil(first.beat - first.ms));
        double actual = -offset;
        int tick = 0;
        boolean anchored = false;
        for (int i = -1; i < lines.size(); i++) {
            Red r = i < 0 ? new Red(-offset, first.beat, first.meter, true)
                    : lines.get(i);
            int tpb = overrides.getOrDefault(i+1,fixed);
            if (tpb == 0) tpb = speed.recommend(r.beat,normalize);
            var point = TimingGrid.Point.plain(tick, r.bpm(), tpb);
            if (!(point.step() >= 1 && point.step() <= 1000))
                throw new IllegalArgumentException("每刻时长超界 " + r.ms);
            TimingGrid.Span span = null;
            if (i + 1 < lines.size()) {
                double end = lines.get(i+1).ms;
                // 过密红线不能因前一次吸附而颠倒。必要时保留当前源边界。
                span = TimingGrid.fit(point, end - actual, compensation, tolerance, -1);
                if (!span.anchored() && i+2 < lines.size() && actual + span.duration() >= lines.get(i+2).ms)
                    span = TimingGrid.fit(point, end - actual, compensation, -1, -1);
                point = span.point();
            }
            rows.add(new Segment(tick, r, tpb, point, anchored, actual, compensation));
            points.add(point);
            if (span != null) {
                tick = Math.addExact(tick, span.ticks());
                actual += span.duration();
                anchored = span.anchored();
            }
        }
        return new Chart(offset, List.copyOf(rows), new TimingGrid(points));
    }
}
