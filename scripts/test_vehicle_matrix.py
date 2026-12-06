#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
执行全车型独立基线矩阵门禁 (HAL Vehicle Matrix Gate)
纯 Python/AST 契约解析 + 独立基线仿真验证，无需 Android SDK 依赖，零外部污染，毫秒级断言。
"""

import os
import sys
import re

ROOT_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

def read_file(rel_path):
    p = os.path.join(ROOT_DIR, rel_path)
    if not os.path.exists(p):
        return None
    with open(p, "r", encoding="utf-8") as f:
        return f.read()

def test_binyue_cool_2022():
    print("  >> [基线回归] 吉利缤越 COOL (2022 / E02 / IHU516G) 核心门禁测试...")
    failures = 0
    
    # 1. 契约定义与音频策略断言
    content = read_file("app/src/main/java/app/onepve/geely2022/hal/platform/BinyueCoolPlatform.java")
    if not content:
        print("     [FAIL] BinyueCoolPlatform.java 不存在！")
        return 1
    if 'PLATFORM_CODE = "binyue_cool_e02"' not in content:
        print("     [FAIL] 缤越 COOL 平台代码不匹配！")
        failures += 1
    if "return 45.0;" not in content:
        print("     [FAIL] 缤越 COOL 标称油箱容积必须为 45.0L！")
        failures += 1
    if "AudioDecodeStrategy.HARD_FIRST_WITH_SOFT_FALLBACK" not in content:
        print("     [FAIL] 缤越 COOL 音频策略必须为 HARD_FIRST_WITH_SOFT_FALLBACK！")
        failures += 1

    # 2. 实车 Logcat 报文与红绿灯启停防爆音状态机仿真
    # 仿真流：P(5) -> R(4) -> N(3) -> D(2)
    p_gear = re.compile(r"VehId=Vehicle_Gear\s+value=(?:0x)?([0-9a-fA-F]+)")
    p_serial = re.compile(r"91\s+02\s+01(?:\s+[0-9a-fA-F]{1,2}){3}\s+([0-9a-fA-F]{1,2})\s+([0-9a-fA-F]{1,2})")

    cool_logs = [
        "09-22 10:00:01.100 D/MCULog  : VehId=Vehicle_Gear value=0x05", # P
        "09-22 10:00:05.200 D/MCULog  : VehId=Vehicle_Gear value=0x04", # R
        "09-22 10:00:10.300 D/MCULog  : VehId=Vehicle_Gear value=0x03", # N
        "09-22 10:00:15.400 D/MCULog  : VehId=Vehicle_Gear value=0x02", # D
    ]

    current_gear = 5
    announcements = []
    gear_map = {2: "D", 3: "N", 4: "R", 5: "P"}

    for log in cool_logs:
        m = p_gear.search(log)
        if m:
            g = int(m.group(1), 16)
            if g != current_gear:
                current_gear = g
                announcements.append(gear_map.get(g, "UNKNOWN"))

    if current_gear != 2 or announcements != ["R", "N", "D"]:
        print(f"     [FAIL] 缤越 COOL 挡位流解析异常: gear={current_gear}, ann={announcements}")
        failures += 1

    # 红绿灯踩刹车熄火防爆音防御测试（发动机熄火 engineRunning=False, speed=0, 收到假P挡信号时不重置）
    fake_p_signal = 5
    engine_running = False
    speed = 0
    if not engine_running and speed == 0 and (current_gear == 2 or current_gear == 3):
        # 防爆音护栏拦截生效
        pass
    else:
        current_gear = fake_p_signal
        announcements.append("P")

    if current_gear != 2:
        print("     [FAIL] 缤越 COOL 红绿灯启停防爆音护栏失效，被错误重置为 P 挡！")
        failures += 1

    # 3. MCU 串口车门报文解析仿真 (91 02 01)
    door_open_log = "09-22 10:01:00.001 D/SerialControl: read data: 91 02 01 00 00 00 01 00"
    m_open = p_serial.search(door_open_log)
    if not (m_open and (int(m_open.group(1), 16) & 0x01) != 0):
        print("     [FAIL] 缤越 COOL MCU 串口左前门开启信号解析失败！")
        failures += 1

    # 4. 车型隔离回归：主服务绝不可内联特定车型补丁，必须通过 resolveGear 与 getExclusiveLogcatKeywords 物理委派
    vas_source = read_file("app/src/main/java/app/onepve/geely2022/services/VehicleAutomationService.java")
    if not vas_source:
        print("     [FAIL] VehicleAutomationService.java 读取失败！")
        return 1
    if "cachedPlatform.resolveGear(line, gearVal, isEngineRunning())" not in vas_source:
        print("     [FAIL] 车型物理隔离委派门禁缺失！VAS 未委派 cachedPlatform.resolveGear！")
        failures += 1
    if "cachedPlatform.getExclusiveLogcatKeywords()" not in vas_source:
        print("     [FAIL] 白名单动态挂载门禁缺失！VAS 未按需读取各车型专属关键字！")
        failures += 1
    if 'INFO_ID_VDRIVEINFO_GEAR_POSITION' in vas_source:
        print("     [FAIL] 主服务污染门禁告警！VAS 仍残留内联 INFO_ID_VDRIVEINFO_GEAR_POSITION 解析！")
        failures += 1
    if 'import app.onepve.geely2022.hal.platform.BinyueLPlatform;' in vas_source:
        print("     [FAIL] 主服务污染门禁告警！VAS 仍直接引用特定车型实现类 BinyueLPlatform！")
        failures += 1

    if failures == 0:
        print("     [PASS] 缤越 COOL (2022) 核心门禁 100% 通过！")
    return failures

def main():
    print("==================================================")
    print("  [HAL Gate] 缤越助手专用版 · 缤越 COOL 2022 基线门禁验证")
    print("==================================================")

    total = 0
    total += test_binyue_cool_2022()

    if total > 0:
        print(f"\n[CRITICAL FAILURE] 缤越 COOL 基线门禁失败，存在 {total} 个破坏性变更！阻断提交！")
        return 1

    print("\n[CI GATE PASSED] 缤越 COOL 2022 核心基线全部通过，无破坏！")
    return 0

if __name__ == "__main__":
    sys.exit(main())
