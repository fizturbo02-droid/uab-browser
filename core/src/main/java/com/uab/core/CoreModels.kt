package com.uab.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

interface DispatcherProvider {
  val main: CoroutineDispatcher
  val io: CoroutineDispatcher
  val default: CoroutineDispatcher
}

class DefaultDispatcherProvider : DispatcherProvider {
  override val main: CoroutineDispatcher = Dispatchers.Main
  override val io: CoroutineDispatcher = Dispatchers.IO
  override val default: CoroutineDispatcher = Dispatchers.Default
}

sealed interface AppResult<out T> {
  data class Success<T>(val value: T) : AppResult<T>
  data class Failure(val error: UabError) : AppResult<Nothing>
}

sealed interface UabError {
  val message: String

  data class Network(override val message: String, val errorCode: Int? = null, val failingUrl: String? = null) : UabError
  data class Storage(override val message: String, val cause: Throwable? = null) : UabError
  data class UnsupportedCapability(override val message: String, val capability: String) : UabError
  data class Validation(override val message: String) : UabError
  data class Execution(override val message: String, val retryable: Boolean = false) : UabError
}

enum class UserAgentMode {
  MOBILE,
  DESKTOP,
}

enum class SearchEngine(
  val displayName: String,
  private val queryTemplate: String,
) {
  DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q=%s"),
  GOOGLE("Google", "https://www.google.com/search?q=%s"),
  BING("Bing", "https://www.bing.com/search?q=%s");

  fun buildSearchUrl(encodedQuery: String): String = queryTemplate.format(encodedQuery)
}

enum class ThemeMode(val displayName: String) {
  SYSTEM("System"),
  LIGHT("Light"),
  DARK("Dark"),
}

data class WebKitCapabilityReport(
  val webViewPackageName: String,
  val webViewVersionName: String,
  val multiProfileSupported: Boolean,
  val renderProcessClientSupported: Boolean,
  val forceDarkSupported: Boolean,
)

data class ModuleBoundaryStatus(
  val moduleName: String,
  val milestoneLabel: String,
  val implemented: Boolean,
  val summary: String,
)
