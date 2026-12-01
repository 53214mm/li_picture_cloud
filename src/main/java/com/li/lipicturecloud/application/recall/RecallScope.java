package com.li.lipicturecloud.application.recall;

import java.util.List;

public record RecallScope(long userId, List<Long> spaceIds) { }
