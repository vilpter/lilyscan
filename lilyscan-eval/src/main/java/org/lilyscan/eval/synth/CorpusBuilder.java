package org.lilyscan.eval.synth;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.lilyscan.core.Versions;
import org.lilyscan.core.ingest.PdfPages;
import org.lilyscan.core.ir.MusicXml;
import org.lilyscan.core.ir.MusicXmlWriter;
import org.lilyscan.core.ir.Score;
import org.lilyscan.core.lilypond.Compile;
import org.lilyscan.core.lilypond.Generate;
import org.lilyscan.core.runtime.Config;
import org.lilyscan.core.runtime.Settings;
import org.lilyscan.core.util.ProcessRunner;

/**
 * {@code lilyscan corpus build} ({@code lilyscan/synth/corpus.py}): for every piece of a spec, the
 * ground truth ({@code ground_truth.musicxml}), its engraving ({@code score.pdf}, a 300 DPI
 * {@code score.png}), a simulated scan ({@code scan.png}) and photo ({@code photo.png}), and a
 * {@code manifest.json} the evaluation harness reads.
 * <p>
 * A piece with a {@code scan} is a real printed page instead: its inputs are that page as a PDF
 * ({@code score.pdf}) and as an image at its own resolution ({@code scan.png}). Nothing is
 * engraved, so the admission checks do not apply; the page is checked by eye against the ground
 * truth and the result recorded in the manifest's {@code review}.
 * <p>
 * A piece from the {@code local} source reads its work from a MusicXML file named relative to the
 * spec rather than from a published collection: ground truth made for this corpus, such as a page
 * transcribed by hand, that is kept outside the repository.
 */
public final class CorpusBuilder {
    private CorpusBuilder() {}

    public static final List<String> VARIANTS = List.of("pdf", "png", "scan", "photo");
    static final Map<String, String> FILES = Map.of("pdf", "score.pdf", "png", "score.png", "scan", "scan.png",
            "photo", "photo.png");
    static final List<String> SCAN_VARIANTS = List.of("pdf", "scan");
    static final int PNG_DPI = 300;
    // Corpus pieces are sized to fit one page, so each raster variant is a single image.
    private static final String ONE_PAGE = "\n\\paper { page-count = #1 }\n";

    /** A built piece. */
    public record Item(CorpusSpec.Piece spec, Path root, String source, String rights, Admission.Result[] admission) {
        Item(CorpusSpec.Piece spec, Path root, String source, String rights) {
            this(spec, root, source, rights, new Admission.Result[1]);
        }

        Path groundTruth() {
            return root.resolve("ground_truth.musicxml");
        }

        boolean complete() {
            if (!Files.isRegularFile(groundTruth())) return false;
            for (String v : variants(spec)) if (!Files.isRegularFile(root.resolve(FILES.get(v)))) return false;
            return true;
        }
    }

    /** The input variants a piece has: a real page has no engraved PNG and no simulated photo. */
    static List<String> variants(CorpusSpec.Piece spec) {
        return spec.scan() != null ? SCAN_VARIANTS : VARIANTS;
    }

    /**
     * Builds the pieces of {@code specPath} into {@code outDir} ({@code only}: just these ids;
     * complete pieces are kept unless {@code force}). Real works are fetched into {@code cache}.
     */
    public static List<Item> build(Path specPath, Path outDir, Set<String> only, boolean force, Path cache,
            Settings s, Consumer<String> log) throws IOException {
        List<Item> items = new ArrayList<>();
        Path specDir = specPath.toAbsolutePath().getParent();
        for (CorpusSpec.Piece spec : CorpusSpec.load(specPath)) {
            Path root = outDir.resolve(spec.id());
            String[] origin = origin(spec, specDir, cache);
            Item item = new Item(spec, root, origin[0], origin[1]);
            if (only != null && !only.contains(spec.id())) {
                // Not rebuilt now, but kept in the manifest (and checked again) when it was built before.
                if (item.complete()) {
                    items.add(item);
                    admit(item, s, log);
                }
                continue;
            }
            items.add(item);
            if (item.complete() && !force) {
                admit(item, s, log);
                continue;
            }
            log.accept("building " + spec.id() + " (" + spec.category() + ")");
            Files.createDirectories(root);
            Score score = spec.generated() ? Generator.build(spec)
                    : Excerpt.of(MusicXml.load(Sources.locate(spec.source(), spec.path(), specDir, cache), "ground-truth"),
                            spec.first(), spec.measures());
            if (!spec.generated()) {
                int fingerings = Excerpt.dropFingeringChords(score);
                if (fingerings > 0) log.accept("  dropped " + fingerings + " fingerings entered as chord symbols");
                int labels = Excerpt.dropVerseLabels(score);
                if (labels > 0) log.accept("  dropped " + labels + " verse labels typed into the lyrics");
            }
            if (!spec.generated() && (score.title == null || score.title.isBlank())) score.title = spec.work();
            MusicXmlWriter.write(score, item.groundTruth(), MusicXmlWriter.Options.ENGRAVING);
            if (spec.scan() != null) {
                Path pdf = specDir.resolve(spec.scan().pdf());
                scanInputs(pdf, spec.scan().page(), root);
                log.accept("  page " + spec.scan().page() + " of " + pdf.getFileName() + ", measures " + spec.first()
                        + " to " + (spec.first() + spec.measures() - 1) + "; check it by eye");
                continue;
            }
            Path png = engrave(item.groundTruth(), root, s, spec.engraver());
            Degrade.Image clean = Degrade.load(png);
            Degrade.savePng(Degrade.scan(clean, degradeSeed(spec, 1)), root.resolve("scan.png"));
            Degrade.savePng(Degrade.photo(clean, degradeSeed(spec, 2)), root.resolve("photo.png"));
            admit(item, s, log);
        }
        writeManifest(outDir, specPath, items);
        return items;
    }

    /**
     * A real page's inputs in {@code root}: page {@code page} (from 1) of {@code pdf} as a one-page
     * {@code score.pdf}, and as {@code scan.png} at the page's own resolution. A page that renders
     * blank (an image PDFBox cannot decode, such as some JPEG 2000 scans) is refused.
     */
    static void scanInputs(Path pdf, int page, Path root) throws IOException {
        java.awt.image.BufferedImage img = PdfPages.renderNative(pdf, page);
        if (blank(img)) throw new IOException("page " + page + " of " + pdf.getFileName() + " renders blank");
        Files.createDirectories(root);
        Files.deleteIfExists(root.resolve(FILES.get("pdf")));
        PdfPages.select(pdf, List.of(page), root.resolve(FILES.get("pdf")));
        if (!javax.imageio.ImageIO.write(img, "png", root.resolve(FILES.get("scan")).toFile())) {
            throw new IOException("cannot write " + root.resolve(FILES.get("scan")));
        }
    }

    /** Whether a grayscale page has no dark pixel at all (sampled every 4 pixels). */
    static boolean blank(java.awt.image.BufferedImage img) {
        for (int y = 0; y < img.getHeight(); y += 4) {
            for (int x = 0; x < img.getWidth(); x += 4) if ((img.getRGB(x, y) & 0xff) < 128) return false;
        }
        return true;
    }

    /** Runs the admission checks on a built item and logs a rejection (not on a real page). */
    static void admit(Item item, Settings s, Consumer<String> log) throws IOException {
        if (item.spec().scan() != null) return;
        Path ly = item.spec().engraver().equals("musicxml2ly") ? item.root().resolve("score.ly")
                : item.root().resolve("ly").resolve("main.ly");
        Admission.Result r = Admission.check(MusicXml.load(item.groundTruth(), "ground-truth"), ly,
                item.root().resolve("score.pdf"), s);
        item.admission()[0] = r;
        if (!r.passed()) {
            log.accept("REJECTED " + item.spec().id() + ": " + r.findings().size() + " finding(s)");
            for (Map<String, Object> f : r.findings()) {
                log.accept("  " + f.get("check") + (f.containsKey("staff") ? " " + f.get("staff") : "")
                        + (f.containsKey("measure") ? " m. " + f.get("measure") : "") + ": " + f.get("message"));
            }
        }
    }

    /**
     * The seed of a piece's scan ({@code k = 1}) or photo ({@code k = 2}): Python's
     * {@code seed * 10 + k}, mixed with the piece id, so that pieces sharing a seed (every real
     * work has seed 0) are still degraded differently.
     */
    static long degradeSeed(CorpusSpec.Piece spec, int k) {
        return (spec.seed() * 10L + k) ^ ((long) spec.id().hashCode() << 32);
    }

    /**
     * {@code [source, rights]} for the manifest. A {@code local} work has no pinned revision, so its
     * source names the file and its SHA-256: a corrected transcription shows as a new digest.
     */
    static String[] origin(CorpusSpec.Piece spec, Path specDir, Path cache) {
        if (spec.generated()) return new String[] {"generated", null};
        Path file = Sources.locate(spec.source(), spec.path(), specDir, cache);
        String label = switch (spec.source()) {
            case Sources.MUSIC21 -> "music21 corpus: " + spec.work();
            case Sources.LIEDER -> "OpenScore Lieder: " + spec.work();
            case Sources.QUARTETS -> "OpenScore String Quartets: " + spec.work();
            case Sources.LOCAL -> "local file: " + spec.work() + " (" + spec.path() + ", sha256 "
                    + Sources.digest(file) + ")";
            default -> spec.source() + ": " + spec.work();
        };
        return new String[] {label, Sources.rights(spec.source(), file)};
    }

    /** Engraves into {@code outDir/score.pdf} and {@code outDir/score.png} (one page each); returns the PNG. */
    static Path engrave(Path musicxml, Path outDir, Settings s, String engraver) throws IOException {
        Path ly;
        if (engraver.equals("musicxml2ly")) {
            ly = outDir.resolve("score.ly");
            List<String> cmd = new ArrayList<>(Compile.lilypondTool("musicxml2ly", s));
            cmd.addAll(List.of("--output", ly.toString(), musicxml.toString()));
            ProcessRunner.Result r = ProcessRunner.run(cmd, null, s.lilypondTimeoutS());
            if (r.returncode() != 0 || !Files.isRegularFile(ly)) {
                throw new IOException("musicxml2ly failed for " + musicxml.getFileName() + ":\n" + tail(r.stderr()));
            }
        } else {
            Path root = outDir.resolve("ly");
            Generate.writeProject(MusicXml.load(musicxml, "ground-truth"), root);
            ly = root.resolve("main.ly");
        }
        Files.writeString(ly, Files.readString(ly, StandardCharsets.UTF_8) + ONE_PAGE, StandardCharsets.UTF_8);
        Compile.Result result = Compile.compileLy(ly, outDir, List.of("pdf", "png"), false,
                List.of("-dresolution=" + PNG_DPI), s);
        List<Path> pngs = result.outputs().stream().filter(p -> p.toString().endsWith(".png")).sorted().toList();
        List<Path> pdfs = result.outputs().stream().filter(p -> p.toString().endsWith(".pdf")).toList();
        if (!result.ok() || pngs.size() != 1 || pdfs.size() != 1) {
            throw new IOException("LilyPond did not produce one PDF and one PNG page for " + musicxml.getFileName()
                    + " (pdf=" + pdfs.size() + ", png=" + pngs.size() + "):\n" + tail(result.log()));
        }
        Path pdf = pdfs.get(0), png = pngs.get(0);
        if (!pdf.getFileName().toString().equals("score.pdf")) {
            pdf = Files.move(pdf, outDir.resolve("score.pdf"), StandardCopyOption.REPLACE_EXISTING);
        }
        if (!png.getFileName().toString().equals("score.png")) {
            png = Files.move(png, outDir.resolve("score.png"), StandardCopyOption.REPLACE_EXISTING);
        }
        return png;
    }

    private static String tail(String s) {
        return s.length() <= 2000 ? s : s.substring(s.length() - 2000);
    }

    /** The {@code review} entries of an existing manifest, by item id. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> previousReviews(Path manifest) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!Files.isRegularFile(manifest)) return out;
        try {
            Map<String, Object> old = new ObjectMapper().readValue(manifest.toFile(), Map.class);
            for (Object o : (List<Object>) old.getOrDefault("items", List.of())) {
                Map<String, Object> i = (Map<String, Object>) o;
                if (i.get("review") != null) out.put(String.valueOf(i.get("id")), i.get("review"));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    static Path writeManifest(Path outDir, Path specPath, List<Item> items) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("generator", "lilyscan " + Versions.APP);
        manifest.put("lilypond", Config.LILYPOND_VERSION);
        manifest.put("spec", specPath.getFileName().toString());
        manifest.put("license", "Generated pieces: project content (AGPL-3.0-or-later); lyric texts are "
                + "public domain. Corpus works: see each item's source and rights.");
        Map<String, Object> reviews = previousReviews(outDir.resolve("manifest.json"));
        List<Map<String, Object>> list = new ArrayList<>();
        for (Item item : items) {
            Map<String, Object> m = new LinkedHashMap<>(item.spec().toMap());
            m.put("source", item.source());
            if (item.rights() != null) m.put("rights", item.rights());
            m.put("ground_truth", outDir.relativize(item.groundTruth()).toString().replace('\\', '/'));
            Map<String, String> inputs = new LinkedHashMap<>();
            for (String v : variants(item.spec())) inputs.put(v, outDir.relativize(item.root().resolve(FILES.get(v))).toString().replace('\\', '/'));
            m.put("inputs", inputs);
            if (item.admission()[0] != null) m.put("admission", item.admission()[0].toMap());
            // The by-eye review is recorded by hand; a rebuild keeps it.
            if (reviews.containsKey(item.spec().id())) m.put("review", reviews.get(item.spec().id()));
            list.add(m);
        }
        manifest.put("items", list);
        Path path = outDir.resolve("manifest.json");
        try {
            Files.createDirectories(outDir);
            String json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT).writeValueAsString(manifest);
            Files.writeString(path, json + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return path;
    }
}
