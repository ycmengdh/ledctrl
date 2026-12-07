import tkinter as tk
from datetime import datetime
from tkinter import messagebox, ttk

import serial
from serial.tools import list_ports


HEADER = 0xA0
MAX_BRIGHTNESS = 255
BAUD_RATE = 9600
SLIDER_INTERVAL_MS = 50
POLL_INTERVAL_MS = 20
MAX_LOG_LINES = 600


def brightness_frame(level):
    return bytes((HEADER, level, (HEADER + level) & 0xFF))


class EchoParser:
    def __init__(self):
        self.buffer = bytearray()

    def feed(self, data):
        self.buffer.extend(data)
        levels = []
        while self.buffer:
            start = self.buffer.find(HEADER)
            if start < 0:
                self.buffer.clear()
                break
            del self.buffer[:start]
            if len(self.buffer) < 3:
                break
            level = self.buffer[1]
            if self.buffer[2] == (HEADER + level) & 0xFF:
                levels.append(level)
                del self.buffer[:3]
            else:
                del self.buffer[0]
        return levels


class LedControl:
    def __init__(self, root):
        self.root = root
        self.port = None
        self.port_names = {}
        self.parser = EchoParser()
        self.pending_level = None
        self.pending_send = None
        self.last_nonzero = MAX_BRIGHTNESS

        self.port_choice = tk.StringVar(root)
        self.connection_status = tk.StringVar(root, "未连接")
        self.confirmed_status = tk.StringVar(root, "设备亮度 · 等待回传")
        self.level_text = tk.StringVar(root, str(MAX_BRIGHTNESS))
        self.slider_level = tk.DoubleVar(root, MAX_BRIGHTNESS)

        self.create_ui()
        self.refresh_ports()
        self.update_controls()
        self.poll_job = root.after(POLL_INTERVAL_MS, self.poll_serial)
        root.protocol("WM_DELETE_WINDOW", self.close)

    def create_ui(self):
        self.root.title("USB 串口调光")
        self.root.geometry("680x550")
        self.root.minsize(560, 450)
        self.root.columnconfigure(0, weight=1)
        self.root.rowconfigure(3, weight=1)

        style = ttk.Style(self.root)
        style.theme_use("clam")
        style.configure(".", font=("Microsoft YaHei UI", 10))
        style.configure("Title.TLabel", font=("Microsoft YaHei UI", 19, "bold"))
        style.configure("Meta.TLabel", foreground="#47615d")
        style.configure("Power.TButton", padding=(12, 5), foreground="#fff", background="#146359")
        style.map("Power.TButton", background=[("disabled", "#54706c"), ("active", "#19776a")])

        header = ttk.Frame(self.root, padding=(20, 17, 20, 8))
        header.grid(row=0, column=0, sticky="ew")
        ttk.Label(header, text="USB 串口调光", style="Title.TLabel").pack(anchor="w")
        ttk.Label(header, text="9600 · 8N1 · 无流控", style="Meta.TLabel").pack(anchor="w")

        connection = ttk.Frame(self.root, padding=(20, 5, 20, 8))
        connection.grid(row=1, column=0, sticky="ew")
        connection.columnconfigure(1, weight=1)
        ttk.Label(connection, text="串口").grid(row=0, column=0, padx=(0, 9))
        self.port_menu = ttk.Combobox(connection, textvariable=self.port_choice, state="readonly")
        self.port_menu.grid(row=0, column=1, sticky="ew")
        self.port_menu.bind("<<ComboboxSelected>>", lambda _: self.update_controls())
        self.refresh_button = ttk.Button(connection, text="刷新", width=6, command=self.refresh_ports)
        self.refresh_button.grid(row=0, column=2, padx=8)
        self.connect_button = ttk.Button(connection, text="连接", width=8, command=self.toggle_connection)
        self.connect_button.grid(row=0, column=3)
        ttk.Label(connection, textvariable=self.connection_status, style="Meta.TLabel").grid(
            row=1, column=1, columnspan=3, sticky="w", pady=(5, 0)
        )

        controls = ttk.LabelFrame(self.root, text="亮度", padding=(12, 8))
        controls.grid(row=2, column=0, sticky="ew", padx=20, pady=(0, 8))
        controls.columnconfigure(1, weight=1)
        self.on_button = ttk.Button(controls, text="开灯", style="Power.TButton",
                                    command=lambda: self.select_level(self.last_nonzero))
        self.on_button.grid(row=0, column=0, sticky="w")
        self.off_button = ttk.Button(controls, text="关灯", command=lambda: self.select_level(0))
        self.off_button.grid(row=0, column=1, sticky="w", padx=7)
        self.entry = ttk.Entry(controls, textvariable=self.level_text, width=6, justify="center")
        self.entry.grid(row=0, column=2, padx=(0, 7))
        self.entry.bind("<Return>", lambda _: self.apply_input())
        self.apply_button = ttk.Button(controls, text="设置亮度", command=self.apply_input)
        self.apply_button.grid(row=0, column=3)

        self.slider = ttk.Scale(controls, from_=0, to=MAX_BRIGHTNESS, orient="horizontal",
                               variable=self.slider_level, command=self.slide)
        self.slider.grid(row=1, column=0, columnspan=4, sticky="ew", pady=(10, 2))
        self.slider.bind("<ButtonRelease-1>", lambda _: self.flush_slider())
        ttk.Label(controls, text="0", style="Meta.TLabel").grid(row=2, column=0, sticky="w")
        ttk.Label(controls, text="255", style="Meta.TLabel").grid(row=2, column=3, sticky="e")
        ttk.Label(controls, textvariable=self.confirmed_status).grid(row=3, columnspan=4, sticky="w")

        terminal = ttk.LabelFrame(self.root, text="收发记录 · HEX", padding=(8, 6))
        terminal.grid(row=3, column=0, sticky="nsew", padx=20, pady=(0, 16))
        terminal.columnconfigure(0, weight=1)
        terminal.rowconfigure(1, weight=1)
        ttk.Button(terminal, text="清空", width=6, command=self.clear_log).grid(
            row=0, column=0, sticky="e", pady=(0, 5)
        )
        self.log = tk.Text(terminal, height=7, wrap="word", state="disabled", bd=0,
                           padx=8, pady=6, bg="#172c32", fg="#d7f0e9", font=("Consolas", 11))
        self.log.grid(row=1, column=0, sticky="nsew")
        scroll = ttk.Scrollbar(terminal, command=self.log.yview)
        scroll.grid(row=1, column=1, sticky="ns")
        self.log.configure(yscrollcommand=scroll.set)
        self.log.tag_configure("TX", foreground="#8ad8f4")
        self.log.tag_configure("RX", foreground="#a8f0ba")

    def refresh_ports(self):
        selected = self.port_names.get(self.port_choice.get())
        try:
            ports = sorted(list_ports.comports())
        except OSError as error:
            self.connection_status.set(f"扫描串口失败 · {error}")
            return
        self.port_names = {
            f"{port.device} · {port.description}": port.device for port in ports
        }
        self.port_menu.configure(values=tuple(self.port_names))
        selection = next((label for label, port in self.port_names.items() if port == selected), None)
        self.port_choice.set(selection or next(iter(self.port_names), ""))
        self.connection_status.set("未连接" if ports else "未检测到串口，请插入 USB 转串口后点刷新")
        self.update_controls()

    def update_controls(self):
        connected = self.port is not None
        state = "normal" if connected else "disabled"
        for widget in (self.on_button, self.off_button, self.entry, self.apply_button, self.slider):
            widget.configure(state=state)
        self.port_menu.configure(state="disabled" if connected else "readonly")
        self.refresh_button.configure(state="disabled" if connected else "normal")
        self.connect_button.configure(text="断开" if connected else "连接",
                                      state="normal" if connected or self.port_choice.get() else "disabled")

    def toggle_connection(self):
        if self.port is not None:
            self.disconnect("已断开")
            return
        device = self.port_names.get(self.port_choice.get())
        if not device:
            return
        try:
            self.port = serial.Serial(device, baudrate=BAUD_RATE, bytesize=serial.EIGHTBITS,
                                      parity=serial.PARITY_NONE, stopbits=serial.STOPBITS_ONE,
                                      timeout=0, write_timeout=0.15, xonxoff=False,
                                      rtscts=False, dsrdtr=False)
        except (OSError, ValueError) as error:
            self.append_log(f"连接失败 · {error}")
            self.connection_status.set(f"无法打开 {device}，请确认串口已插入且未被其他程序占用")
            return
        self.parser = EchoParser()
        self.connection_status.set(f"已连接 · {device}")
        self.update_controls()

    def disconnect(self, message):
        self.cancel_slider()
        if self.port is not None:
            try:
                self.port.close()
            except OSError as error:
                self.append_log(f"关闭串口失败 · {error}")
            self.port = None
        self.connection_status.set(message)
        self.confirmed_status.set("设备亮度 · 等待回传")
        self.update_controls()

    def apply_input(self):
        try:
            level = int(self.level_text.get())
        except ValueError:
            level = -1
        if not 0 <= level <= MAX_BRIGHTNESS:
            messagebox.showwarning("亮度设置", "请输入 0 到 255 的整数。", parent=self.root)
            self.entry.focus_set()
            self.entry.selection_range(0, tk.END)
            return
        self.select_level(level)

    def select_level(self, level):
        self.cancel_slider()
        self.slider_level.set(level)
        self.level_text.set(str(level))
        self.send_level(level)

    def slide(self, value):
        level = round(float(value))
        self.level_text.set(str(level))
        self.pending_level = level
        if self.pending_send is None:
            self.pending_send = self.root.after(SLIDER_INTERVAL_MS, self.flush_slider)

    def cancel_slider(self):
        if self.pending_send is not None:
            self.root.after_cancel(self.pending_send)
        self.pending_send = None
        self.pending_level = None

    def flush_slider(self):
        level = self.pending_level
        self.cancel_slider()
        if level is not None:
            self.send_level(level)

    def send_level(self, level):
        if self.port is None:
            return
        frame = brightness_frame(level)
        try:
            count = self.port.write(frame)
            if count != len(frame):
                raise serial.SerialTimeoutException(f"只发送了 {count} / {len(frame)} 字节")
        except OSError as error:
            self.append_log(f"发送失败 · {error}")
            self.disconnect("发送失败，请检查设备并重新连接")
            return
        self.append_log(frame.hex(" ").upper(), "TX")

    def poll_serial(self):
        if self.port is not None:
            try:
                data = self.port.read(min(self.port.in_waiting, 1024))
            except OSError as error:
                self.append_log(f"接收失败 · {error}")
                self.disconnect("串口已断开，请检查连接")
            else:
                if data:
                    self.append_log(data.hex(" ").upper(), "RX")
                    for level in self.parser.feed(data):
                        self.confirmed_status.set(f"设备亮度 · {level} / 255")
                        if level > 0:
                            self.last_nonzero = level
        self.poll_job = self.root.after(POLL_INTERVAL_MS, self.poll_serial)

    def append_log(self, text, direction=""):
        self.log.configure(state="normal")
        timestamp = datetime.now().strftime("%H:%M:%S.%f")[:-3]
        line = f"{timestamp}  {direction + '  ' if direction else ''}{text}\n"
        self.log.insert(tk.END, line, direction)
        line_count = int(self.log.index("end-1c").split(".")[0]) - 1
        if line_count > MAX_LOG_LINES:
            self.log.delete("1.0", f"{line_count - MAX_LOG_LINES + 1}.0")
        self.log.see(tk.END)
        self.log.configure(state="disabled")

    def clear_log(self):
        self.log.configure(state="normal")
        self.log.delete("1.0", tk.END)
        self.log.configure(state="disabled")

    def close(self):
        self.root.after_cancel(self.poll_job)
        self.disconnect("已断开")
        self.root.destroy()


if __name__ == "__main__":
    window = tk.Tk()
    LedControl(window)
    window.mainloop()
