package com.chaos.ai.prompt;

import java.util.List;
import java.util.Optional;

/**
 * 提示词存储端口。版本内容不可修改，改动内容必须发布新版本，否则评测结果与历史调用无法对应。
 *
 * @author Michael
 * @since 4.4.0
 */
public interface PromptRepository {

    /**
     * 查询指定版本。
     */
    Optional<PromptTemplate> find(String name, String version);

    /**
     * 查询当前发布状态。
     *
     * @return 提示词不存在或没有启用任何版本时为空
     */
    Optional<PromptRelease> release(String name);

    /**
     * 列出全部版本号。
     */
    List<String> versions(String name);
}
