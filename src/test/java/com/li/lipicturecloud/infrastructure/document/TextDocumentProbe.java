package com.li.lipicturecloud.infrastructure.document;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.nio.file.Path;

/** 用法：java -Xmx96m -XX:+UseSerialGC -cp "target/classes;target/test-classes" com.li.lipicturecloud.infrastructure.document.TextDocumentProbe <文件...> */
public class TextDocumentProbe {
    public static void main(String[] args) {
        var reader = new TextDocumentReader(TextDocumentReader.Limits.defaults());
        int index = 0;
        for (String arg : args) {
            System.gc();
            for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans()) p.resetPeakUsage();
            long started = System.nanoTime();
            String result;
            try {
                var doc = reader.read(Path.of(arg), DocumentFormat.ofFileName(arg));
                result = "块 " + doc.blocks().size() + "（标题 " + doc.blocks().stream().filter(TextBlock::heading).count() + "）";
            } catch (TextDocumentReader.InvalidTextDocumentException e) {
                result = "拒绝 " + e.code();
            }
            long peak = 0;
            for (MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans())
                if (p.getType() == MemoryType.HEAP) peak += p.getPeakUsage().getUsed();
            System.out.printf("%s | %s | %d ms | 堆峰值 %.1f MB%n", ++index, result,
                    (System.nanoTime() - started) / 1_000_000, peak / 1048576.0);
        }
    }
}
