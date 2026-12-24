package com.pocketagent.tools

import com.pocketagent.core.llm.ToolDefinition

class ToolRegistry(tools: List<AgentTool> = emptyList()) {
    private val map = linkedMapOf<String, AgentTool>()

    init {
        tools.forEach { register(it) }
    }

    fun register(tool: AgentTool) {
        map[tool.name] = tool
    }

    fun get(name: String): AgentTool? = map[name]

    fun all(): List<AgentTool> = map.values.toList()

    fun definitions(predicate: (AgentTool) -> Boolean = { true }): List<ToolDefinition> =
        map.values.filter(predicate).map {
            ToolDefinition(
                name = it.name,
                description = it.description,
                parametersSchema = it.parametersSchema
            )
        }
}
