package com.li.lipicturecloud.mapper;

import com.li.lipicturecloud.domain.keep.Keep;
import com.li.lipicturecloud.domain.keep.KeepRow;
import org.apache.ibatis.annotations.*;

import java.time.Instant;
import java.util.*;

public interface KeepMapper {
    String COLUMNS = "id,userId,assetId,queryText,note,rev,keptAt";
    String BY_OWNER = "SELECT " + COLUMNS + " FROM asset_keep WHERE userId=#{userId} AND assetId=#{assetId}";
    String IDS = "<foreach collection='ids' item='key' open='(' separator=',' close=')'>#{key}</foreach>";

    @Select(BY_OWNER)
    Optional<Keep> find(@Param("userId") long userId, @Param("assetId") long assetId);

    @Select("<script>SELECT " + COLUMNS + " FROM asset_keep WHERE userId=#{userId} AND id IN " + IDS + "</script>")
    List<Keep> findByIds(@Param("userId") long userId, @Param("ids") Collection<Long> ids);

    @Select(BY_OWNER + " FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Optional<Keep> lock(@Param("userId") long userId, @Param("assetId") long assetId);

    @Select("SELECT rev FROM asset_keep WHERE id=#{id} FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Optional<Long> lockRev(@Param("id") long id);

    @Insert("INSERT INTO asset_keep (" + COLUMNS + ") VALUES (#{id},#{userId},#{assetId},#{queryText},#{note},#{rev},#{keptAt})")
    void insert(Keep keep);

    @Update("""
            UPDATE asset_keep SET queryText=#{query}, note=#{note}, keptAt=#{keptAt},
                rev=#{next}, updateTime=CURRENT_TIMESTAMP WHERE id=#{id} AND rev=#{expected}
            """)
    int update(@Param("id") long id, @Param("expected") long expectedRev, @Param("query") String query,
               @Param("note") String note, @Param("keptAt") Instant keptAt, @Param("next") long newRev);

    @Delete("DELETE FROM asset_keep WHERE id=#{id} AND rev=#{expected}")
    int delete(@Param("id") long id, @Param("expected") long expectedRev);

    @Select("<script>SELECT id AS keepId,rev FROM asset_keep WHERE assetId IN " + IDS + " ORDER BY id FOR UPDATE</script>")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<KeepRow> lockByAssets(@Param("ids") Collection<Long> ids);

    @Delete("""
            <script>DELETE FROM asset_keep WHERE (id,rev) IN
            <foreach collection="rows" item="row" open="(" separator="," close=")">
                (#{row.keepId},#{row.rev})
            </foreach></script>
            """)
    int deleteLocked(@Param("rows") Collection<KeepRow> rows);

    @Select("<script>SELECT id AS keepId,rev FROM asset_keep WHERE id IN " + IDS + "</script>")
    List<KeepRow> revs(@Param("ids") Collection<Long> ids);

    @Select("SELECT " + COLUMNS + " FROM asset_keep WHERE id>#{after} ORDER BY id LIMIT #{limit}")
    List<Keep> page(@Param("after") long afterId, @Param("limit") int limit);

    @Select("SELECT " + COLUMNS + " FROM asset_keep k WHERE NOT EXISTS " +
            "(SELECT 1 FROM asset a WHERE a.id=k.assetId) ORDER BY k.id LIMIT #{limit}")
    List<Keep> withoutAsset(@Param("limit") int limit);
}
