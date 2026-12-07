# HK32F0301MJ4M7C 串口调光

固件针对 HK32F0301MxxC 系列的 HK32F0301MJ4M7C（SOP8）。使用 Arm GNU Toolchain 构建，在项目根目录执行 `powershell -ExecutionPolicy Bypass -File .\mcu\build.ps1`。用支持 HK32F0301MxxC 的烧录器写入 `build/ledctrl.hex`。如果用 `build/ledctrl.bin`，写入地址为 `0x08000000`。

用 ST‑LINK 时，双击 `flash.bat` 即可编译并烧录最新固件。脚本先自动连接，必要时会提示按住板子的 RESET，看到 `RELEASE RESET NOW` 再松手。看到 `PASS` 就表示烧录和读回校验已通过。日志和备份保存在 `build/flash-*` 子目录。脚本使用已安装的 OpenOCD 和 Arm GNU Toolchain。

如果短按 RESET 时只能读到 SWD ID，改用 `flash-hold-reset.bat`。看到 `READY` 后按住 RESET，看到 `RELEASE RESET NOW` 再松手。该脚本通过 ST‑LINK/V2 设置复位停机，再交给 OpenOCD 烧录。此模式还需要 Python 3。

| SOP8 脚号 | 功能 | 接法 |
| --- | --- | --- |
| 1 | PA1 / UART1_TX | 接 USB 转串口 RX |
| 2 | VSS | 与 USB 转串口共地 |
| 3 | PD7 / UART1_RX | 接 USB 转串口 TX |
| 6 | PC4 / TIM2_CH4 | 接 LED 驱动的低有效控制端 |

用与板子电平匹配的 TTL 串口。ST‑LINK 的 SWCLK 接第 5 脚 PB5，SWDIO 接第 8 脚，NRST 接第 7 脚。若串口 TX 线之前接在 PB5，请移到 PD7（第 3 脚）。

串口为 9600 波特率、8 数据位、1 停止位、无校验和无流控。命令固定为 3 个原始字节，`A0 <亮度> <校验和>`。校验和取 `0xA0 + 亮度` 的低 8 位。每收到一条有效指令，固件更新亮度并原样回传三字节。校验错误的帧不会改变亮度。帧内字节间隔超过约 20 ms 时，固件丢弃未收完的帧。

| 十进制亮度 | 原始字节 | LED 输出 |
| --- | --- | --- |
| 0 | `A0 00 A0` | 常高，关闭 |
| 1 | `A0 01 A1` | 约 3.13% 低电平占空比，等于旧版第 8 档 |
| 128 | `A0 80 20` | 约 51.57% 低电平占空比 |
| 255 | `A0 FF 9F` | 常低，全亮 |

上电或复位后默认关灯。串口初始化完成后，固件主动发送一次 `A0 00 A0`。检查时先打开串口工具的 HEX 接收，再按板子的 RESET。PC4 使用标称 4 kHz 硬件 PWM，标称周期为 250 µs。新的占空比在定时器周期边界生效。

亮度 1 到 255 按线性占空比分布，从实测刚能点亮的旧版第 8 档一直调到全亮。
