package com.li.lipicturecloud.application.recall;

public interface RecallScopeResolver {
    /** 本人可见的空间：自己创建的空间（私有和团队）+ 作为成员加入的团队空间；已删除的空间不算。 */
    RecallScope resolve(long userId);
}
