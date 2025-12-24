package com.anrrepro

import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.WritableNativeMap
import com.facebook.react.fabric.FabricUIManager
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.uimanager.events.EventDispatcher
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CyclicBarrier
import java.lang.reflect.Method

class ANRTriggerModule(reactContext: ReactApplicationContext) : ReactContextBaseJavaModule(reactContext) {

    override fun getName(): String {
        return "ANRTrigger"
    }

    @ReactMethod
    fun triggerSimultaneousMountUnmount(count: Int, promise: Promise) {
        try {
            val fabricUIManager = UIManagerHelper.getUIManager(reactApplicationContext, 2) as? FabricUIManager
            if (fabricUIManager == null) {
                promise.reject("NO_FABRIC", "FabricUIManager not available - is Fabric enabled?")
                return
            }

            // Try to find ANY methods that touch the ShadowTreeRegistry
            fabricUIManager.javaClass.declaredMethods.forEach { method ->
                Log.d("ANRTrigger", "  Method: ${method.name} - params: ${method.parameterTypes.joinToString()}")
            }

            // Try various method names that might exist
            val possibleMethods = listOf(
                "receiveEvent" to arrayOf(Integer.TYPE, Integer.TYPE, String::class.java, com.facebook.react.bridge.WritableMap::class.java),
                "updateRootLayoutSpecs" to arrayOf(Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE, Integer.TYPE),
                "onHostResume" to emptyArray<Class<*>>(),
                "onHostPause" to emptyArray<Class<*>>(),
                "synchronouslyUpdateViewOnUIThread" to arrayOf(Integer.TYPE, com.facebook.react.bridge.ReadableMap::class.java)
            )

            var foundMethod: Method? = null
            for ((methodName, params) in possibleMethods) {
                try {
                    foundMethod = fabricUIManager.javaClass.getDeclaredMethod(methodName, *params)
                        .apply { isAccessible = true }
                    Log.d("ANRTrigger", "Found method: $methodName")
                    break
                } catch (e: Exception) {
                    Log.d("ANRTrigger", "Method not found: $methodName")
                }
            }

            if (foundMethod == null) {
                promise.reject("NO_METHODS", "Could not find any suitable methods to trigger lock contention")
                return
            }

            Log.d("ANRTrigger", "Using method: ${foundMethod.name} to create deadlock")

            // Strategy:
            // 1. Spawn background threads to hold locks
            // 2. Then force MAIN THREAD to wait on those locks
            // 3. This blocks UI thread -> Android ANR dialog after 5 seconds for representation

            val barrier = CyclicBarrier(count)
            val executor = Executors.newFixedThreadPool(count)

            // Launch background threads that will hold locks
            for (i in 1..count) {
                executor.submit {
                    try {
                        barrier.await()
                        Log.d("ANRTrigger", "Background Thread-${Thread.currentThread().id} acquiring locks")

                        // Hold the lock by calling method in tight loop
                        for (iteration in 1..10000) {
                            try {
                                when (foundMethod.name) {
                                    "receiveEvent" -> foundMethod.invoke(fabricUIManager, 1, 1, "topChange", WritableNativeMap())
                                    "updateRootLayoutSpecs" -> foundMethod.invoke(fabricUIManager, 1, 100, 100, 100, 100)
                                    "onHostResume" -> foundMethod.invoke(fabricUIManager)
                                    "onHostPause" -> foundMethod.invoke(fabricUIManager)
                                    "synchronouslyUpdateViewOnUIThread" -> foundMethod.invoke(fabricUIManager, 1, WritableNativeMap())
                                }
                            } catch (e: Exception) {
                                // Ignore
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("ANRTrigger", "Error in background thread: ${e.message}")
                    }
                }
            }

            // Give background threads a moment to start holding locks
            Thread.sleep(100)

            // NOW: Block the MAIN THREAD by calling the method from UI thread
            // This is what causes the ANR - main thread waiting on lock held by background threads
            Handler(Looper.getMainLooper()).post {
                Log.d("ANRTrigger", "MAIN THREAD: Attempting to acquire lock (this will block!)")
                try {
                    // This call will BLOCK because background threads hold the locks
                    // After 5 seconds, Android shows ANR dialog
                    for (i in 1..1000) {
                        when (foundMethod.name) {
                            "receiveEvent" -> foundMethod.invoke(fabricUIManager, 1, 1, "topChange", WritableNativeMap())
                            "updateRootLayoutSpecs" -> foundMethod.invoke(fabricUIManager, 1, 100, 100, 100, 100)
                            "onHostResume" -> foundMethod.invoke(fabricUIManager)
                            "onHostPause" -> foundMethod.invoke(fabricUIManager)
                            "synchronouslyUpdateViewOnUIThread" -> foundMethod.invoke(fabricUIManager, 1, WritableNativeMap())
                        }
                    }
                    Log.d("ANRTrigger", "MAIN THREAD: Completed (no ANR occurred)")
                } catch (e: Exception) {
                    Log.e("ANRTrigger", "MAIN THREAD: Exception: ${e.message}")
                }
            }

            // Don't wait for latch - we WANT the main thread to block
            Log.d("ANRTrigger", "Background threads running, main thread will block soon...")

            // Immediately resolve promise since we're intentionally blocking the main thread
            promise.resolve("ANR trigger initiated - main thread will block in ~100ms")

        } catch (e: Exception) {
            Log.e("ANRTrigger", "Error in triggerSimultaneousMountUnmount: ${e.message}", e)
            promise.reject("ERROR", e.message, e)
        }
    }

    @ReactMethod
    fun forceReanimatedCommitDuringMount(promise: Promise) {
        try {
            Log.d("ANRTrigger", "Forcing 3-way race condition: reportMount + stopSurface + UIManager operations")

            val fabricUIManager = UIManagerHelper.getUIManager(reactApplicationContext, 2) as? FabricUIManager
            if (fabricUIManager == null) {
                promise.reject("NO_FABRIC", "FabricUIManager not available")
                return
            }

            // Get methods via reflection
            val reportMountMethod: Method? = try {
                fabricUIManager.javaClass.getDeclaredMethod("reportMount", Integer.TYPE)
            } catch (e: Exception) { null }

            val stopSurfaceMethod: Method? = try {
                fabricUIManager.javaClass.getDeclaredMethod("stopSurface", Integer.TYPE)
            } catch (e: Exception) { null }

            // Try to find a method that triggers Reanimated commit
            val commitMethod: Method? = try {
                // Try synchronouslyUpdateViewOnUIThread which might trigger shadow tree operations
                fabricUIManager.javaClass.getDeclaredMethod(
                    "synchronouslyUpdateViewOnUIThread",
                    Integer.TYPE,
                    com.facebook.react.bridge.ReadableMap::class.java
                )
            } catch (e: Exception) {
                Log.w("ANRTrigger", "synchronouslyUpdateViewOnUIThread not found: ${e.message}")
                null
            }

            // Use barrier to make all 3 threads start at EXACTLY the same instant
            val barrier = CyclicBarrier(3)
            val executor = Executors.newFixedThreadPool(3)
            val surfaceId = 1000

            // Thread 1: Main thread - reportMount (needs lock_shared)
            executor.submit {
                try {
                    barrier.await()
                    Log.d("ANRTrigger", "Thread 1 (main): reportMount($surfaceId) → lock_shared")
                    reportMountMethod?.invoke(fabricUIManager, surfaceId)
                } catch (e: Exception) {
                    Log.e("ANRTrigger", "Thread 1 error: ${e.message}", e)
                }
            }

            // Thread 2: Background - stopSurface (needs EXCLUSIVE lock)
            executor.submit {
                try {
                    barrier.await()
                    Log.d("ANRTrigger", "Thread 2 (bg): stopSurface($surfaceId) → EXCLUSIVE lock")
                    stopSurfaceMethod?.invoke(fabricUIManager, surfaceId)
                } catch (e: Exception) {
                    Log.e("ANRTrigger", "Thread 2 error: ${e.message}", e)
                }
            }

            // Thread 3: JS thread - Simulate Reanimated commit (needs lock_shared)
            executor.submit {
                try {
                    barrier.await()
                    Log.d("ANRTrigger", "Thread 3 (js): UIManager operation → lock_shared")

                    if (commitMethod != null) {
                        val props = WritableNativeMap()
                        commitMethod.invoke(fabricUIManager, surfaceId, props)
                    } else {
                        // Fallback to any UIManager operation that touches shadow tree
                        fabricUIManager.onRequestEventBeat()
                    }
                } catch (e: Exception) {
                    Log.e("ANRTrigger", "Thread 3 error: ${e.message}", e)
                }
            }

            executor.shutdown()
            val finished = executor.awaitTermination(5, TimeUnit.SECONDS)

            if (finished) {
                promise.resolve("Race condition completed")
            } else {
                Log.w("ANRTrigger", "Race condition timed out - DEADLOCK LIKELY OCCURRED")
                promise.resolve("Race condition timed out - possible deadlock")
            }

        } catch (e: Exception) {
            Log.e("ANRTrigger", "Error in forceReanimatedCommitDuringMount: ${e.message}", e)
            promise.reject("ERROR", e.message, e)
        }
    }
}