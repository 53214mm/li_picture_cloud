package com.li.lipicturecloud.infrastructure.document;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

class PdfPageReaderTest {
    @TempDir Path dir;
    final PdfPageReader reader = new PdfPageReader(PdfPageReader.Limits.defaults());

    @Test void textPagesAreExtractedInOrderWithoutRendering() throws Exception {
        Path f = TestPdfs.text(dir, "a.pdf", 5, Map.of(4, "ZEPHYR LANTERN 7731"));
        List<PdfPageReader.Page> pages = new ArrayList<>();
        assertThat(reader.read(f, pages::add)).isTrue();
        assertThat(pages).extracting(PdfPageReader.Page::pageNo).containsExactly(1, 2, 3, 4, 5);
        assertThat(pages.get(3).text()).contains("ZEPHYR LANTERN 7731");
        assertThat(pages).allMatch(p -> p.jpeg() == null && !p.unreadable());
    }

    @Test void imageOnlyPageIsRenderedAsJpegWithinLimits() throws Exception {
        Path f = TestPdfs.scanned(dir, "s.pdf", 595, 842, 1240);
        List<PdfPageReader.Page> pages = new ArrayList<>();
        reader.read(f, pages::add);
        byte[] jpeg = pages.getFirst().jpeg();
        assertThat(pages.getFirst().unreadable()).isFalse();
        assertThat(jpeg).isNotNull();
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(jpeg));
        assertThat(Math.max(img.getWidth(), img.getHeight())).isLessThanOrEqualTo(1600);
    }

    @Test void undecodableImageDoesNotProduceAWhiteJpeg() throws Exception {
        List<PdfPageReader.Page> pages = new ArrayList<>();
        assertThat(reader.read(TestPdfs.unreadableImage(dir), pages::add)).isTrue();
        assertThat(pages).singleElement().satisfies(page -> {
            assertThat(page.pageNo()).isEqualTo(1);
            assertThat(page.unreadable()).isTrue();
            assertThat(page.jpeg()).isNull();
        });
    }

    @Test void onlyPageWithBrokenImageIsUnreadable() throws Exception {
        List<PdfPageReader.Page> pages = new ArrayList<>();
        assertThat(reader.read(TestPdfs.unreadableMiddlePage(dir), pages::add)).isTrue();
        assertThat(pages).extracting(PdfPageReader.Page::pageNo, PdfPageReader.Page::unreadable)
                .containsExactly(tuple(1, false), tuple(2, true), tuple(3, false));
        assertThat(pages.get(0).jpeg()).isNotEmpty();
        assertThat(pages.get(1).jpeg()).isNull();
        assertThat(pages.get(2).jpeg()).isNotEmpty();
    }

    @Test void hugePageIsScaledDownToMaxSide() throws Exception {
        Path f = TestPdfs.scanned(dir, "poster.pdf", 5000, 5000, 400);
        List<PdfPageReader.Page> pages = new ArrayList<>();
        reader.read(f, pages::add);
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(pages.getFirst().jpeg()));
        assertThat(Math.max(img.getWidth(), img.getHeight())).isEqualTo(1600);
    }

    @Test void sinkCanStopEarly() throws Exception {
        Path f = TestPdfs.text(dir, "a.pdf", 5, Map.of());
        AtomicInteger seen = new AtomicInteger();
        assertThat(reader.read(f, p -> seen.incrementAndGet() < 2)).isFalse();
        assertThat(seen).hasValue(2);
    }

    @Test void inspectReportsPageCount() throws Exception {
        assertThat(reader.inspect(TestPdfs.text(dir, "a.pdf", 3, Map.of())).pageCount()).isEqualTo(3);
    }

    @ParameterizedTest
    @CsvSource({"NOT_PDF", "ENCRYPTED", "TOO_MANY_PAGES", "TOO_LARGE", "EMPTY"})
    void inspectRejects(String code) throws Exception {
        Path f = switch (code) {
            case "NOT_PDF" -> TestPdfs.bytes(dir, "g.pdf", "hello".getBytes());
            case "ENCRYPTED" -> TestPdfs.encrypted(dir, "open-me");
            case "TOO_MANY_PAGES" -> TestPdfs.text(dir, "e.pdf", 101, Map.of());
            case "TOO_LARGE" -> TestPdfs.bytes(dir, "big.pdf", new byte[21 * 1024 * 1024]);
            default -> TestPdfs.bytes(dir, "empty.pdf", new byte[0]);
        };
        assertThatThrownBy(() -> reader.inspect(f))
                .isInstanceOf(PdfPageReader.InvalidPdfException.class)
                .extracting("code").isEqualTo(code);
    }

    @Test void ownerPasswordOnlyPdfIsAccepted() throws Exception {
        assertThat(reader.inspect(TestPdfs.encrypted(dir, "")).pageCount()).isEqualTo(1);
    }
}
