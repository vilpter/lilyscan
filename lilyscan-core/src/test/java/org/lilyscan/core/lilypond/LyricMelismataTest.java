package org.lilyscan.core.lilypond;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lilyscan.core.ir.MusicXml;
import org.lilyscan.core.runtime.Settings;
import org.lilyscan.core.util.ProcessRunner;

/**
 * Verses stay under their notes after a slurred melisma and across a tie (#130): the verse has a
 * token for every sounding note and switches off LilyPond's melisma rule, which would otherwise
 * pass over the notes after the first under a slur.
 */
class LyricMelismataTest {
    @TempDir
    Path dir;

    /** C5( D5) E5 F5~ | F5 G5 A5: "one" over a slur, "two", "three" tied over the bar, "four", "five". */
    private static final String SONG = """
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name>Voice</part-name></score-part></part-list>
              <part id="P1">
                <measure number="1">
                  <attributes><divisions>1</divisions><key><fifths>0</fifths></key>
                    <time><beats>4</beats><beat-type>4</beat-type></time><clef><sign>G</sign><line>2</line></clef></attributes>
                  <note><pitch><step>C</step><octave>5</octave></pitch><duration>1</duration><voice>1</voice><type>quarter</type>
                    <notations><slur type="start" number="1"/></notations>
                    <lyric number="1"><syllabic>single</syllabic><text>one</text></lyric></note>
                  <note><pitch><step>D</step><octave>5</octave></pitch><duration>1</duration><voice>1</voice><type>quarter</type>
                    <notations><slur type="stop" number="1"/></notations></note>
                  <note><pitch><step>E</step><octave>5</octave></pitch><duration>1</duration><voice>1</voice><type>quarter</type>
                    <lyric number="1"><syllabic>single</syllabic><text>two</text></lyric></note>
                  <note><pitch><step>F</step><octave>5</octave></pitch><duration>1</duration><tie type="start"/><voice>1</voice>
                    <type>quarter</type><notations><tied type="start"/></notations>
                    <lyric number="1"><syllabic>single</syllabic><text>three</text></lyric></note>
                </measure>
                <measure number="2">
                  <note><pitch><step>F</step><octave>5</octave></pitch><duration>1</duration><tie type="stop"/><voice>1</voice>
                    <type>quarter</type><notations><tied type="stop"/></notations></note>
                  <note><pitch><step>G</step><octave>5</octave></pitch><duration>1</duration><voice>1</voice><type>quarter</type>
                    <lyric number="1"><syllabic>single</syllabic><text>four</text></lyric></note>
                  <note><pitch><step>A</step><octave>5</octave></pitch><duration>2</duration><voice>1</voice><type>half</type>
                    <lyric number="1"><syllabic>single</syllabic><text>five</text></lyric></note>
                </measure>
              </part>
            </score-partwise>
            """;

    /** Logs every printed syllable with the moment it is engraved at (in whole notes). */
    private static final String SYLLABLE_LOG = """
            \\layout {
              \\context {
                \\Lyrics
                \\consists #(lambda (context)
                  (make-engraver
                    (acknowledgers
                      ((lyric-syllable-interface engraver grob source-engraver)
                        (let ((text (ly:grob-property grob 'text)))
                          (if (and (string? text) (not (string-null? text)))
                            (ly:message "SYLLABLE ~a ~a" text
                              (ly:moment-main (ly:context-current-moment context)))))))))
              }
            }
            """;

    private LyProject project() throws Exception {
        Path xml = Files.writeString(dir.resolve("song.musicxml"), SONG);
        return Generate.generateProject(MusicXml.load(xml));
    }

    @Test
    void everyNoteHasAToken() throws Exception {
        String verse = project().files().values().stream().filter(t -> t.contains("\\lyricmode {")).findFirst()
                .orElseThrow();
        String body = verse.substring(verse.indexOf("\\lyricmode {"));
        List<String> lines = body.lines().map(String::strip).toList();
        assertEquals("\\set ignoreMelismata = ##t", lines.get(1));
        // The slurred D and the tied F each take a placeholder.
        assertEquals("one _ two three", lines.get(2));
        assertEquals("_ four five", lines.get(3));
    }

    @Test
    void lilypondPutsEachSyllableUnderItsNote() throws Exception {
        Settings s = Settings.fromEnv();
        Assumptions.assumeTrue(Compile.lilypondVersion(s) != null, "LilyPond not found (set LILYPOND_BIN)");
        String single = SingleFile.singleFile(project().files());
        int afterVersion = single.indexOf('\n') + 1;
        Path ly = Files.writeString(dir.resolve("song.ly"),
                single.substring(0, afterVersion) + SYLLABLE_LOG + single.substring(afterVersion));
        ProcessRunner.Result r = ProcessRunner.run(List.of(s.lilypondBin(), "-dbackend=null", "-o",
                dir.resolve("song").toString(), ly.toString()), dir, s.lilypondTimeoutS());
        assertEquals(0, r.returncode(), r.stderr());
        List<String> got = new ArrayList<>();
        Matcher m = Pattern.compile("SYLLABLE (\\S+) (\\S+)").matcher(r.stdout() + r.stderr());
        while (m.find()) got.add(m.group(1) + "@" + m.group(2));
        // C at 0, E at 1/2, F at 3/4, G at 5/4, A at 3/2.
        assertEquals(List.of("one@0", "two@1/2", "three@3/4", "four@5/4", "five@3/2"), got);
    }
}
