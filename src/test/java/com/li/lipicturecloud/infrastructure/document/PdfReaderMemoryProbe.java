package com.li.lipicturecloud.infrastructure.document;

import java.nio.file.Path;

public class PdfReaderMemoryProbe {
    public static void main(String[] args) {
        PdfPageReader reader = new PdfPageReader(PdfPageReader.Limits.defaults());
        for (String arg : args) {
            Path path = Path.of(arg);
            int[] counts = new int[2];
            long start = System.nanoTime();
            reader.read(path, page -> {
                counts[0]++;
                if (page.jpeg() != null) counts[1]++;
                return true;
            });
            Runtime rt = Runtime.getRuntime();
            System.out.printf("%s | 页数 %d | 渲染页 %d | 耗时 %d ms | 结束时堆占用 %d MiB%n",
                    path.getFileName(), counts[0], counts[1], (System.nanoTime() - start) / 1_000_000,
                    (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024));
        }
    }
}
