package factory.config

/**
 * Environment lookup where a blank value means "unset". Compose and shells pass unset variables through as empty
 * strings (`${VAR:-}`), and `env[key] ?: default` would treat that as a real value: an empty model name, an empty
 * base URL.
 */
fun Map<String, String>.nonBlank(key: String): String? = this[key]?.trim()?.takeIf { it.isNotEmpty() }
