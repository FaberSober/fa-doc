package com.faber.api.dm.doc.ai;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * 可插拔 AI 工具条件装配：
 * 仅当类路径存在 {@code fa-ai} 的 {@code AgentToolProvider} 时才导入并注册 {@link DocToolProvider}；
 * 当业务项目仅引入 {@code fa-doc} 而不引入 {@code fa-ai} 时，本配置类不会触发任何 {@code fa-ai} 类加载。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "com.faber.api.ai.runtime.tool.AgentToolProvider")
@Import(DocToolProvider.class)
public class DocAiToolConfiguration {
}
