package com.li.lipicturecloud.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 工作区投影只读权限所需的字段和聚合数，不取原件地址、文档内容或片段正文。 */
public interface WorkspaceSummaryMapper {
    record Access(Long spaceId, Long ownerId, int spaceType, String memberRole) {}
    record Total(long spaceId, long originals) {}
    record Classification(long spaceId, long originals, long ready, long preparing, long failed) {}

    @Select("""
            SELECT s.id AS spaceId, s.userId AS ownerId, s.spaceType, m.spaceRole AS memberRole
            FROM space s LEFT JOIN space_user m ON m.spaceId = s.id AND m.userId = #{userId}
            WHERE s.userId = #{userId} AND s.isDelete = 0 ORDER BY s.id
            """)
    List<Access> owned(@Param("userId") long userId);

    @Select("""
            SELECT s.id AS spaceId, s.userId AS ownerId, s.spaceType, m.spaceRole AS memberRole
            FROM space_user m JOIN space s ON s.id = m.spaceId
            WHERE m.userId = #{userId} AND s.spaceType = 1 AND s.isDelete = 0 ORDER BY s.id
            """)
    List<Access> joined(@Param("userId") long userId);

    // 图片动态分表只支持同片的一组 ID。静态分表不传 userId，以覆盖团队内所有上传者。
    String GROUP_SPACES = """
            o.spaceId IN
            <foreach collection="ids" item="id" separator="," open="(" close=")">#{id}</foreach>
            GROUP BY o.spaceId
            </script>
            """;

    // 原件表的主键已唯一。COUNT(DISTINCT id) 在静态跨片时会被改写成逐件返回 ID。
    @Select("""
            <script>
            SELECT o.spaceId, COUNT(*) AS originals
            FROM picture o WHERE o.isDelete = 0 AND
            """ + GROUP_SPACES)
    List<Total> countPictures(@Param("ids") List<Long> ids);

    @Select("""
            <script>
            SELECT o.spaceId, COUNT(*) AS originals FROM document o WHERE
            """ + GROUP_SPACES)
    List<Total> countDocuments(@Param("ids") List<Long> ids);

    // 以原件为基准。即使关联不唯一，也只保留一条未分类的原件。多个有效段只判存在。
    @Select("""
            <script>
            SELECT o.spaceId, COUNT(*) AS originals,
                   SUM(CASE WHEN a.status = 'READY' AND EXISTS
                       (SELECT 1 FROM asset_segment seg WHERE seg.assetId = a.id AND seg.pageNo = 1)
                       THEN 1 ELSE 0 END) AS ready,
                   SUM(CASE WHEN a.status IN ('PENDING', 'PROCESSING') THEN 1 ELSE 0 END) AS preparing,
                   SUM(CASE WHEN a.status = 'FAILED' THEN 1 ELSE 0 END) AS failed
            FROM picture o LEFT JOIN asset a ON a.pictureId = o.id AND a.spaceId = o.spaceId
                AND a.origin = 'CLOUD' AND a.kind = 'IMAGE' AND a.documentId IS NULL
                AND NOT EXISTS (SELECT 1 FROM asset b WHERE b.pictureId = a.pictureId AND b.id != a.id)
            WHERE o.isDelete = 0 AND
            """ + GROUP_SPACES)
    List<Classification> classifyPictures(@Param("ids") List<Long> ids);

    @Select("""
            <script>
            SELECT o.spaceId, COUNT(*) AS originals,
                   SUM(CASE WHEN a.status = 'READY' AND EXISTS
                       (SELECT 1 FROM asset_segment seg WHERE seg.assetId = a.id AND seg.pageNo BETWEEN 1 AND o.pageCount)
                       THEN 1 ELSE 0 END) AS ready,
                   SUM(CASE WHEN a.status IN ('PENDING', 'PROCESSING') THEN 1 ELSE 0 END) AS preparing,
                   SUM(CASE WHEN a.status = 'FAILED' THEN 1 ELSE 0 END) AS failed
            FROM document o LEFT JOIN asset a ON a.documentId = o.id AND a.spaceId = o.spaceId
                AND a.origin = 'CLOUD' AND a.pictureId IS NULL
                AND ((o.format = 'PDF' AND a.kind = 'PDF') OR (o.format IN ('DOCX','MD','TXT') AND a.kind = 'TEXT'))
                AND NOT EXISTS (SELECT 1 FROM asset b WHERE b.documentId = a.documentId AND b.id != a.id)
            WHERE
            """ + GROUP_SPACES)
    List<Classification> classifyDocuments(@Param("ids") List<Long> ids);
}
