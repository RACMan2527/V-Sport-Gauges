package com.aatorque.stats

// Synchronous replay uses the production processor without an Android session.
private val processors = java.util.WeakHashMap<NativeObd,PidProcessing>()
internal fun NativeObd.read(): ObdFrame =
    processors.getOrPut(this) { PidProcessing() }.process(acquire())
