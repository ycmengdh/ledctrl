# LED 串口调光

通过 USB 转串口控制 HK32F0301MJ4M7C（SOP8）上的 LED。Android 和 Windows 客户端都支持开关、0–255 亮度滑条、数字输入和十六进制收发记录。

| 部分 | 使用方法 |
| --- | --- |
| Android | 下载 [APK](https://github.com/ycmengdh/ledctrl/releases/download/v2.1/USB-Serial-Control-v2.1.apk)，安装后通过 USB OTG 接入转串口，点「连接 USB 串口」并授权。源码在 [`app/`](app/)。 |
| Windows | 安装 Python 3 后双击 [`pc/start.bat`](pc/start.bat)，选择 COM 口并连接。首次启动会安装 pySerial。见 [PC 说明](pc/README.md)。 |
| MCU | 下载 [HEX 固件](https://github.com/ycmengdh/ledctrl/releases/download/v2.1/ledctrl-HK32F0301MJ4M7C-v2.1.hex) 烧录，或用 [`mcu/flash.bat`](mcu/flash.bat) 编译并通过 ST‑LINK 烧录。见 [烧录说明](mcu/README.md)。 |

## 串口接线

使用与板子电平匹配的 TTL 转串口。转串口 TX 接 MCU **PD7（第 3 脚）**，RX 接 **PA1（第 1 脚）**，两端共地。LED 由 **PC4（第 6 脚）**输出的低有效 4 kHz PWM 控制。

串口使用 **9600、8N1、无流控**。指令为三个原始字节 `A0 <亮度> <校验和>`，校验和取 `0xA0 + 亮度` 的低 8 位。MCU 原样回传有效指令，上电时主动发一次关灯帧 `A0 00 A0`。发送 `A0 01 A1` 设置最低亮度，发送 `A0 FF 9F` 设置全亮。
