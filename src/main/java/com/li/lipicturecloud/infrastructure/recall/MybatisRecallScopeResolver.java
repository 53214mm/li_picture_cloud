package com.li.lipicturecloud.infrastructure.recall;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.li.lipicturecloud.application.recall.*;
import com.li.lipicturecloud.mapper.SpaceMapper;
import com.li.lipicturecloud.mapper.SpaceUserMapper;
import com.li.lipicturecloud.model.entity.Space;
import com.li.lipicturecloud.model.entity.SpaceUser;
import lombok.RequiredArgsConstructor;
import java.util.*;

@RequiredArgsConstructor
public class MybatisRecallScopeResolver implements RecallScopeResolver {
    private final SpaceMapper spaces;
    private final SpaceUserMapper memberships;

    @Override public RecallScope resolve(long userId) {
        Set<Long> visible=new LinkedHashSet<>();
        spaces.selectList(new LambdaQueryWrapper<Space>().select(Space::getId)
                .eq(Space::getUserId,userId)).forEach(s -> visible.add(s.getId()));
        List<Long> joined=memberships.selectList(new LambdaQueryWrapper<SpaceUser>().select(SpaceUser::getSpaceId)
                .eq(SpaceUser::getUserId,userId)).stream().map(SpaceUser::getSpaceId).toList();
        if (!joined.isEmpty()) spaces.selectList(new LambdaQueryWrapper<Space>().select(Space::getId)
                .eq(Space::getSpaceType,1).in(Space::getId,joined)).forEach(s -> visible.add(s.getId()));
        return new RecallScope(userId,List.copyOf(visible));
    }
}
