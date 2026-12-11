package com.havi.musiclink.interop

import java.io.File
import kotlin.system.exitProcess

/**
 * Interop harness, phone side. Usage: PhoneSim <device_sim binary> <output dir> [d2p|raw|engine|v11|v12|v16]
 *
 * Writes one directory per session (transcript, intent.json, the device's event log, artwork
 * files) for tools/interop/check.py, and prints its own PASS/FAIL lines. Exit status 1 when any
 * Kotlin-side check failed.
 */
fun main(args: Array<String>) {
    if (args.size < 2) {
        System.err.println("usage: PhoneSim <device_sim> <out-dir> [d2p|raw|engine|v11|v12|v16]")
        exitProcess(2)
    }
    val exe = args[0]
    val root = File(args[1]).apply { mkdirs() }
    val only = args.getOrNull(2)
    if (only != null && only !in setOf("d2p", "raw", "engine", "v11", "v12", "v16")) {
        // a typo would otherwise run nothing and "pass"
        System.err.println("unknown scenario set \"$only\" (d2p, raw, engine, v11, v12 or v16)")
        exitProcess(2)
    }
    if (only == null || only == "d2p") {
        println("-- device -> phone (firmware encoders + Packetizer -> Kotlin PacketReader + DeviceMessage) and differentials")
        deviceToPhone(root, exe)
    }
    if (only == null || only == "raw") {
        println("-- phone -> device, protocol level (PhoneFrames + LinkScheduler + PacketWriter -> firmware Receiver)")
        rawScenarios(root, exe)
    }
    if (only == null || only == "engine") {
        println("-- closed loop (Kotlin LinkEngine <-> firmware Receiver)")
        engineScenarios(root, exe)
    }
    if (only == null || only == "v11") {
        println("-- v1.1 (§9): display settings round trip, lyrics, INFO additions")
        v11Scenarios(root, exe)
    }
    if (only == null || only == "v12") {
        println("-- v1.2 (§10): UPDATE_MODE -> UPDATE_STATUS, INFO buildId")
        v12Scenarios(root, exe)
    }
    if (only == null || only == "v16") {
        println("-- v1.6 (§14): POWER_OFF, drawn lyric lines, INFO additions")
        v16Scenarios(root, exe)
    }
    exitProcess(if (Report.summary() == 0) 0 else 1)
}
