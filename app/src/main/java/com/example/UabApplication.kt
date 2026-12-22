package com.example

import android.app.Application
import com.example.di.UabAppContainer

class UabApplication : Application() {
  lateinit var appContainer: UabAppContainer
    private set

  override fun onCreate() {
    super.onCreate()
    appContainer = UabAppContainer(this)
  }
}
