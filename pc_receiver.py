import socket
import json
import threading
import queue
import tkinter as tk
from tkinter import messagebox
import winsound
import time

class PcOrderReceiver:
    def __init__(self, root, port=8888):
        self.root = root
        self.port = port
        self.order_queue = queue.Queue()
        self.orders = []
        
        # UI 스타일 테마 설정 (프리미엄 딥 다크 모드)
        self.bg_color = "#121212"      # 메인 배경
        self.card_bg = "#1E1E1E"       # 주문 카드 배경
        self.accent_color = "#FFEE58"  # 강조색 (노란색)
        self.text_color = "#FFFFFF"    # 기본 텍스트
        self.gray_text = "#B0B0B0"     # 서브 텍스트
        self.confirm_btn_bg = "#2E7D32"# 확인 버튼 배경 (초록)
        self.confirm_btn_fg = "#FFFFFF"# 확인 버튼 글씨
        
        self.root.title("Calling Voice - 메인 PC 주문 수신 프로그램")
        self.root.geometry("640x720")
        self.root.configure(bg=self.bg_color)
        
        # 상단 타이틀 바
        self.title_frame = tk.Frame(self.root, bg=self.card_bg, height=80)
        self.title_frame.pack(fill=tk.X, side=tk.TOP)
        self.title_frame.pack_propagate(False)
        
        # 로컬 IP 구하기
        self.local_ip = self.get_local_ip()
        
        self.title_label = tk.Label(
            self.title_frame, 
            text=" Calling Voice 주문 수신 관제", 
            font=("Inter", 20, "bold"), 
            bg=self.card_bg, 
            fg=self.accent_color
        )
        self.title_label.pack(side=tk.LEFT, padx=20, pady=20)
        
        self.ip_label = tk.Label(
            self.title_frame, 
            text=f"접속 정보: {self.local_ip}:{self.port}", 
            font=("Inter", 12, "bold"), 
            bg=self.card_bg, 
            fg=self.gray_text
        )
        self.ip_label.pack(side=tk.RIGHT, padx=20, pady=25)
        
        # 메인 주문 리스트 영역 (스크롤바 포함)
        self.canvas_frame = tk.Frame(self.root, bg=self.bg_color)
        self.canvas_frame.pack(fill=tk.BOTH, expand=True, padx=20, pady=20)
        
        self.canvas = tk.Canvas(self.canvas_frame, bg=self.bg_color, highlightthickness=0)
        self.scrollbar = tk.Scrollbar(self.canvas_frame, orient="vertical", command=self.canvas.yview)
        
        self.scrollable_frame = tk.Frame(self.canvas, bg=self.bg_color)
        self.scrollable_frame.bind(
            "<Configure>",
            lambda e: self.canvas.configure(scrollregion=self.canvas.bbox("all"))
        )
        
        self.canvas.create_window((0, 0), window=self.scrollable_frame, anchor="nw", width=580)
        self.canvas.configure(yscrollcommand=self.scrollbar.set)
        
        self.canvas.pack(side="left", fill="both", expand=True)
        self.scrollbar.pack(side="right", fill="y")
        
        # 수신 대기 상태 표시용 웰컴 라벨
        self.empty_label = tk.Label(
            self.scrollable_frame, 
            text="대기 중...\n\n태블릿에서 사장님을 부르고 주문을 완료하면\n여기에 실시간으로 표시됩니다.", 
            font=("Inter", 14), 
            bg=self.bg_color, 
            fg=self.gray_text, 
            pady=150
        )
        self.empty_label.pack(fill=tk.BOTH, expand=True)
        
        # 백그라운드 소켓 서버 스레드 가동
        self.server_thread = threading.Thread(target=self.start_socket_server, daemon=True)
        self.server_thread.start()
        
        # 큐 모니터링 시작 (스레드 세이프 GUI 업데이트용)
        self.root.after(100, self.process_queue)

    def get_local_ip(self):
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.connect(("8.8.8.8", 80))
            ip = s.getsockname()[0]
            s.close()
            return ip
        except Exception:
            return "127.0.0.1"

    def start_socket_server(self):
        server_socket = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        server_socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            server_socket.bind(("0.0.0.0", self.port))
            server_socket.listen(5)
            print(f"Server is listening on port {self.port}...")
            
            while True:
                client_socket, addr = server_socket.accept()
                threading.Thread(target=self.handle_client, args=(client_socket,), daemon=True).start()
        except Exception as e:
            print(f"Socket server error: {e}")
            self.root.after(0, lambda: messagebox.showerror("서버 에러", f"포트 {self.port}를 바인딩할 수 없습니다.\n{e}"))

    def handle_client(self, client_socket):
        try:
            data = client_socket.recv(4096)
            if data:
                json_str = data.decode("utf-8")
                print(f"Received data: {json_str}")
                order_data = json.loads(json_str)
                self.order_queue.put(order_data)
        except Exception as e:
            print(f"Error handling client data: {e}")
        finally:
            client_socket.close()

    def process_queue(self):
        while not self.order_queue.empty():
            try:
                order_data = self.order_queue.get_nowait()
                self.add_order_card(order_data)
                self.play_ding_sound()
            except queue.Empty:
                break
        self.root.after(100, self.process_queue)

    def play_ding_sound(self):
        # 11. PC 프로그램: 띵 소리 출력 (winsound 사용)
        try:
            # 주파수 880Hz (높은 라 음), 지속시간 300ms
            winsound.Beep(880, 300)
            time.sleep(0.05)
            winsound.Beep(1109, 200) # 경쾌하고 밝은 복합음
        except Exception:
            # 윈도우 비프음 차선책
            try:
                winsound.MessageBeep(winsound.MB_ICONASTERISK)
            except Exception:
                pass

    def add_order_card(self, order_data):
        # 첫 주문 수신 시 웰컴 라벨 지우기
        if self.empty_label:
            self.empty_label.destroy()
            self.empty_label = None
            
        table = order_data.get("table", "알 수 없음")
        orders = order_data.get("orders", [])
        order_time = order_data.get("time", "")

        # 주문 카드 컨테이너 프레임
        card = tk.Frame(self.scrollable_frame, bg=self.card_bg, bd=2, relief=tk.RIDGE, padx=15, pady=15)
        card.pack(fill=tk.X, pady=10, padx=5)
        
        # 좌측 주문 텍스트 정보 프레임
        info_frame = tk.Frame(card, bg=self.card_bg)
        info_frame.pack(side=tk.LEFT, fill=tk.BOTH, expand=True)
        
        table_label = tk.Label(
            info_frame, 
            text=f"{table}번 테이블", 
            font=("Inter", 18, "bold"), 
            bg=self.card_bg, 
            fg=self.accent_color
        )
        table_label.pack(anchor="w")
        
        # 복합 주문 아이템 표시
        if orders:
            for ord_item in orders:
                item_name = ord_item.get("item", "알 수 없음")
                qty = ord_item.get("qty", 1)
                
                # 불판교체 등 특수 항목 대응
                detail_text = "👉 불판 교체" if item_name in ["불판교체", "불판 교체"] else f"👉 {item_name} {qty}개 추가"
                
                order_detail = tk.Label(
                    info_frame, 
                    text=detail_text, 
                    font=("Inter", 16, "bold"), 
                    bg=self.card_bg, 
                    fg=self.text_color
                )
                order_detail.pack(anchor="w", pady=2)
        else:
            # 단일 품목 하위 호환
            item_name = order_data.get("item", "알 수 없음")
            qty = order_data.get("count", 1)
            detail_text = "👉 불판 교체" if item_name in ["불판교체", "불판 교체"] else f"👉 {item_name} {qty}개 추가"
            order_detail = tk.Label(
                info_frame, 
                text=detail_text, 
                font=("Inter", 16, "bold"), 
                bg=self.card_bg, 
                fg=self.text_color
            )
            order_detail.pack(anchor="w", pady=2)
        
        time_label = tk.Label(
            info_frame, 
            text=f"시간: {order_time}", 
            font=("Inter", 10), 
            bg=self.card_bg, 
            fg=self.gray_text
        )
        time_label.pack(anchor="w", pady=(5, 0))
        
        # 12. 직원 확인 버튼
        confirm_btn = tk.Button(
            card, 
            text="직원 확인", 
            font=("Inter", 12, "bold"), 
            bg=self.confirm_btn_bg, 
            fg=self.confirm_btn_fg, 
            activebackground="#1B5E20",
            activeforeground="#FFFFFF",
            relief=tk.FLAT,
            padx=20,
            pady=10,
            command=lambda c=card: self.confirm_order(c)
        )
        confirm_btn.pack(side=tk.RIGHT, padx=10)
        
        self.orders.append(card)

    def confirm_order(self, card):
        # 12. 직원 확인 버튼 클릭 시 화면에서 해당 카드 완전 삭제
        card.destroy()
        if card in self.orders:
            self.orders.remove(card)
            
        # 모든 주문이 처리되었으면 웰컴 라벨 복구
        if not self.orders:
            self.restore_empty_label()

    def restore_empty_label(self):
        self.empty_label = tk.Label(
            self.scrollable_frame, 
            text="대기 중...\n\n태블릿에서 사장님을 부르고 주문을 완료하면\n여기에 실시간으로 표시됩니다.", 
            font=("Inter", 14), 
            bg=self.bg_color, 
            fg=self.gray_text, 
            pady=150
        )
        self.empty_label.pack(fill=tk.BOTH, expand=True)

if __name__ == "__main__":
    root = tk.Tk()
    app = PcOrderReceiver(root, port=8888)
    root.mainloop()
