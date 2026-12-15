package com.li.lipicturecloud.infrastructure.document;

import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.image.*;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.*;
import java.util.Map;

public final class TestPdfs {
    static final PDFont FONT = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

    /** pages 页文字 PDF；clues 的 key 为页码（从 1 开始），value 写进该页正文。每页正文都超过 50 个字母。 */
    public static Path text(Path dir, String name, int pages, Map<Integer, String> clues) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            for (int p = 1; p <= pages; p++) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                try (var cs = new PDPageContentStream(doc, page)) {
                    cs.beginText(); cs.setFont(FONT, 11); cs.newLineAtOffset(60, 760);
                    cs.showText("Chapter body text for page " + p + " of the sample document, long enough to count.");
                    cs.newLineAtOffset(0, -18);
                    cs.showText(clues.getOrDefault(p, "Nothing special happens on this page at all."));
                    cs.endText();
                }
            }
            Path file = dir.resolve(name);
            doc.save(file.toFile());
            return file;
        }
    }

    /** 只有一张整页图片、没有文字层的页（模拟扫描件）。widthPt/heightPt 控制页面大小。 */
    public static Path scanned(Path dir, String name, float widthPt, float heightPt, int imagePx) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(widthPt, heightPt));
            doc.addPage(page);
            BufferedImage img = new BufferedImage(imagePx, imagePx * 3 / 2, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(Color.WHITE); g.fillRect(0, 0, img.getWidth(), img.getHeight());
            g.setColor(Color.BLACK); g.fillRect(imagePx / 10, imagePx / 10, imagePx / 2, imagePx / 20);
            g.dispose();
            PDImageXObject x = LosslessFactory.createFromImage(doc, img);
            try (var cs = new PDPageContentStream(doc, page)) { cs.drawImage(x, 0, 0, widthPt, heightPt); }
            Path file = dir.resolve(name);
            doc.save(file.toFile());
            return file;
        }
    }

    public static Path unreadableImage(Path dir) throws IOException {
        return imagePages(dir, "unreadable.pdf", 1, 1);
    }

    public static Path unreadableMiddlePage(Path dir) throws IOException {
        return imagePages(dir, "mixed.pdf", 3, 2);
    }

    private static Path imagePages(Path dir, String name, int count, int unreadablePage) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            for (int number = 1; number <= count; number++) {
                PDPage page = new PDPage(new PDRectangle(480, 180));
                doc.addPage(page);
                PDImageXObject image;
                if (number == unreadablePage) {
                    image = new PDImageXObject(doc, new ByteArrayInputStream(new byte[]{1, 2, 3, 4}),
                            COSName.getPDFName("FooDecode"), 2, 2, 8, PDDeviceGray.INSTANCE);
                } else {
                    var scan = new BufferedImage(960, 360, BufferedImage.TYPE_INT_RGB);
                    Graphics2D g = scan.createGraphics();
                    try {
                        g.setColor(Color.WHITE);
                        g.fillRect(0, 0, scan.getWidth(), scan.getHeight());
                        g.setColor(Color.BLACK);
                        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 42));
                        g.drawString(number == 1 ? "Silver compass at Cedar Hill" : "Copper clock at Willow Bay", 60, 170);
                    } finally {
                        g.dispose();
                    }
                    image = LosslessFactory.createFromImage(doc, scan);
                }
                try (var stream = new PDPageContentStream(doc, page)) {
                    stream.drawImage(image, 0, 0, 480, 180);
                }
            }
            Path file = dir.resolve(name);
            doc.save(file.toFile());
            return file;
        }
    }

    public static Path encrypted(Path dir, String userPassword) throws IOException {
        Path file = dir.resolve("encrypted.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            var policy = new StandardProtectionPolicy("owner", userPassword, new AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(file.toFile());
        }
        return file;
    }

    public static Path bytes(Path dir, String name, byte[] content) throws IOException {
        return Files.write(dir.resolve(name), content);
    }
}
