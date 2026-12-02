package com.li.lipicturecloud.application.recall;

import java.util.List;

public interface RecallEmbedder {
    List<float[]> embedAll(List<String> texts);
}
