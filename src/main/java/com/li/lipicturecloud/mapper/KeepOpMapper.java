package com.li.lipicturecloud.mapper;

import com.li.lipicturecloud.application.keep.KeepOp;
import org.apache.ibatis.annotations.*;
import java.time.Instant;

public interface KeepOpMapper {
    String DAY = "userId=#{op.userId} AND quotaDay=#{op.day}";
    String OP = DAY + " AND id=#{op.id}";

    @Insert("INSERT INTO keep_quota_day(userId,quotaDay) VALUES(#{op.userId},#{op.day}) ON DUPLICATE KEY UPDATE used=used")
    void ensure(@Param("op") KeepOp op);

    @Select("SELECT used FROM keep_quota_day WHERE " + DAY + " FOR UPDATE")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE)
    Integer lockDay(@Param("op") KeepOp op);

    @Select("SELECT count(*) FROM keep_op WHERE " + DAY + " AND status='HELD' AND expiresAt>#{now}")
    int live(@Param("op") KeepOp op, @Param("now") Instant now);

    @Insert("INSERT INTO keep_op(id,userId,quotaDay,status,expiresAt,createTime) VALUES(#{op.id},#{op.userId},#{op.day},'HELD',#{until},#{now})")
    int hold(@Param("op") KeepOp op, @Param("now") Instant now, @Param("until") Instant until);

    @Select("SELECT status FROM keep_op WHERE " + OP + " FOR UPDATE")
    @Options(useCache=false, flushCache=Options.FlushCachePolicy.TRUE, timeout=5)
    String lockOp(@Param("op") KeepOp op);

    @Update("UPDATE keep_quota_day SET used=used+1 WHERE " + DAY)
    int increment(@Param("op") KeepOp op);

    @Update("UPDATE keep_op SET status='DONE' WHERE " + OP + " AND status='HELD' AND expiresAt>#{now}")
    int finish(@Param("op") KeepOp op,@Param("now") Instant now);

    @Delete("DELETE FROM keep_op WHERE " + OP + " AND status='HELD'")
    void release(@Param("op") KeepOp op);
}
