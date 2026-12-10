package com.li.lipicturecloud.infrastructure.document;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 逐页读取 PDF：文字页只抽字，没有文字层的页降采样渲染成 JPEG（需求022 D-03、D-04）。线程安全，无状态。 */
public class PdfPageReader {
    public record Limits(long maxBytes, int maxPages, int minTextChars, int maxSidePx, float maxDpi, float jpegQuality) {
        public static Limits defaults() { return new Limits(20L * 1024 * 1024, 100, 50, 1600, 150f, 0.88f); }
    }
    public record Info(int pageCount) { }
    /** jpeg 为 null 表示文字页；text 已经过 PdfText.normalize。 */
    public record Page(int pageNo, String text, byte[] jpeg) { }
    @FunctionalInterface public interface PageSink { boolean accept(Page page); }   // 返回 false 表示停止

    public static final class InvalidPdfException extends RuntimeException {
        private final String code;   // NOT_PDF / ENCRYPTED / TOO_MANY_PAGES / TOO_LARGE / EMPTY
        public InvalidPdfException(String code) { super(code); this.code = code; }
        public String code() { return code; }
    }

    private final Limits limits;
    public PdfPageReader(Limits limits) { this.limits = limits; }

    /** 上传时调用：大小、文件头、能否打开、页数。 */
    public Info inspect(Path file) {
        long size = sizeOf(file);
        if (size == 0) throw new InvalidPdfException("EMPTY");
        if (size > limits.maxBytes()) throw new InvalidPdfException("TOO_LARGE");
        if (!hasPdfHeader(file)) throw new InvalidPdfException("NOT_PDF");   // 前 1024 字节内出现 "%PDF-"
        try (PDDocument doc = open(file)) {
            int pages = doc.getNumberOfPages();
            if (pages < 1) throw new InvalidPdfException("EMPTY");
            if (pages > limits.maxPages()) throw new InvalidPdfException("TOO_MANY_PAGES");
            return new Info(pages);
        } catch (IOException e) {
            throw new InvalidPdfException("NOT_PDF");
        }
    }

    /** 逐页回调。全部读完返回 true；sink 要求停止返回 false。文件不合规抛 InvalidPdfException；IO 错误抛 UncheckedIOException。 */
    public boolean read(Path file, PageSink sink) {
        Info info = inspect(file);
        try (PDDocument doc = open(file)) {
            PDFTextStripper stripper = new PDFTextStripper();
            PDFRenderer renderer = new PDFRenderer(doc);
            renderer.setSubsamplingAllowed(true);          // D-03：必须开，否则 300dpi 扫描页要 130MB 以上的堆
            for (int i = 1; i <= info.pageCount(); i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                String text = PdfText.normalize(stripper.getText(doc));
                byte[] jpeg = PdfText.visibleChars(text) >= limits.minTextChars() ? null : render(doc, renderer, i - 1);
                if (!sink.accept(new Page(i, text, jpeg))) return false;
            }
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private byte[] render(PDDocument doc, PDFRenderer renderer, int index) throws IOException {
        PDRectangle box = doc.getPage(index).getCropBox();
        float maxPt = Math.max(box.getWidth(), box.getHeight());
        float scale = Math.min(limits.maxSidePx() / maxPt, limits.maxDpi() / 72f);
        BufferedImage image = renderer.renderImage(index, scale, ImageType.RGB);
        try {
            return jpeg(image, limits.jpegQuality());       // ImageIO jpg writer，MODE_EXPLICIT，写进 ByteArrayOutputStream
        } finally {
            image.flush();
        }
    }

    private static PDDocument open(Path file) throws IOException {
        // D-04：不把整份 PDF 读进堆；需要打开密码时抛 InvalidPasswordException（是 IOException 的子类）
        try {
            return Loader.loadPDF(file.toFile(), "", null, null, IOUtils.createTempFileOnlyStreamCache());
        } catch (InvalidPasswordException e) {
            throw new InvalidPdfException("ENCRYPTED");
        }
    }

    private static long sizeOf(Path file) {
        try { return Files.size(file); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private static boolean hasPdfHeader(Path file) {
        try (var in = Files.newInputStream(file)) {
            return new String(in.readNBytes(1024), StandardCharsets.ISO_8859_1).contains("%PDF-");
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private static byte[] jpeg(BufferedImage img, float quality) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionQuality(quality);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
