#!/usr/bin/env python3
"""Модель устройства Rockchip на уровне USB: сервер USB/IP. Maskrom -> загрузчик -> команды Rockusb."""
import socket, struct, sys, os, time
SECT=512; DISK=0x7734000; MB=1<<20
# Запуск: rkemu.py <update.img> <журнал>. Диск не хранится: запись сверяется с прошивкой на лету,
# а в памяти остаётся только то, чего в прошивке нет (загрузчик, таблица разделов, хвосты).
fw=os.open(sys.argv[1],os.O_RDONLY)
LOG=open(sys.argv[2],'w',buffering=1)
state={'booted':False,'stream':{},'maxw':0,'writes':0,'bad':0,'matched':0}
def log(*a): print(*a,file=LOG)
def layout():
    h=os.pread(fw,0x66,0); af=struct.unpack('<I',h[0x21:0x25])[0]; t=os.pread(fw,0x8C+64*0x70,af); out=[]
    for i in range(struct.unpack('<I',t[0x88:0x8C])[0]):
        e=t[0x8C+i*0x70:0x8C+(i+1)*0x70]; pos,lba,_,size=struct.unpack('<IIII',e[0x60:0x70])
        if e[0x52]==72: pos+=struct.unpack('<I',e[0x53:0x57])[0]<<32
        if e[0x57]==72: size+=struct.unpack('<I',e[0x58:0x5C])[0]<<32
        name=e[:32].split(b'\0')[0].decode()
        if lba!=0xFFFFFFFF and name!='parameter': out.append((name,lba,af+pos,size))
    return out
PARTS=layout(); written=set(); extra={}
def expected(lba,n):
    for name,start,pos,size in PARTS:
        off=(lba-start)*SECT
        if 0<=off<size: return os.pread(fw,min(n,size-off),pos+off).ljust(n,b'\0')
def store(lba,data):
    if expected(lba,len(data))==data: written.add((lba,len(data))); state['matched']+=len(data); return
    if expected(lba,1) is not None: state['bad']+=1; log('BAD DATA at',hex(lba))
    for i in range(0,len(data),SECT): extra[lba+i//SECT]=bytes(data[i:i+SECT])
def load(lba,n):
    if (lba,n) in written: return expected(lba,n)
    return b''.join(extra.get(lba+i,b'\0'*SECT) for i in range(n//SECT))
def report():
    import hashlib
    idb=b''.join(extra.get(64+i,b'') for i in range(1024)); log('idb',idb[:4],'copies equal',all(extra.get(64+i)==extra.get(1088+i) for i in range(664)))
    for i in range(3):
        q=0x78+i*0x58; off,cnt=struct.unpack('<HH',idb[q:q+4]); log('idb sha256',i,hashlib.sha256(idb[off*512:(off+cnt)*512]).digest()==idb[q+24:q+56])
    log('gpt',extra[1][:8],extra[DISK-1][:8])
def desc():
    b=state['booted']
    return struct.pack('<BBHBBBBHHHBBBB',18,1,0x0200,0,0,0,64,0x2207,0x350E,0x0223 if b else 0x0100,0,0,3 if b else 0,1)
CFG=struct.pack('<BBHBBBBB',9,2,32,1,1,0,0x80,250)+struct.pack('<BBBBBBBBB',9,4,0,0,2,0xFF,6,5,0)+struct.pack('<BBBBHB',7,5,0x81,2,512,0)+struct.pack('<BBBBHB',7,5,0x02,2,512,0)
def devrec():
    return b'/sys/rk'.ljust(256,b'\0')+b'1-1'.ljust(32,b'\0')+struct.pack('>III',1,2,3)+struct.pack('>HHH',0x2207,0x350E,0x0223 if state['booted'] else 0x100)+bytes([0,0,0,1,1,1])
def recvn(c,n):
    b=bytearray()
    while len(b)<n:
        d=c.recv(min(1<<20,n-len(b)))
        if not d: raise EOFError
        b+=d
    return bytes(b)
def serve(c):
    cbw=None; data=bytearray(); pend=[]
    def ret(seq,status,payload=b'',actual=None):
        c.sendall(struct.pack('>IIIII',3,seq,0,0,0)+struct.pack('>iiiii',status,len(payload) if actual is None else actual,0,0,0)+b'\0'*8+payload)
    msgs=[]   # границы сообщений: короткий пакет завершает приём
    def pump():
        while pend and msgs:
            seq,n=pend.pop(0); m=msgs[0]; out=m[:n]
            if len(m)>n: msgs[0]=m[n:]
            else: msgs.pop(0)
            ret(seq,0,out)
    def run():
        nonlocal cbw
        op=cbw[15]; lba,=struct.unpack('>I',cbw[17:21]); cnt,=struct.unpack('>H',cbw[22:24]); st=0; res=b'\0'*4
        if op==0: res=bytes([0,0,0,6])
        elif op==1: msgs.append(b'EMMC ')
        elif op==0x1a: msgs.append(bytes.fromhex('0040730700040400280001'))
        elif op==0x1b: msgs.append(b'6753'+b'\0'*12)
        elif op==0xaa: msgs.append(bytes([0x05,0x13,0,0,0,0,0,0]))
        elif op==0x2b: msgs.append(bytes([2,0,0,0]))
        elif op==0x14: msgs.append(load(lba,cnt*SECT))
        elif op==0x15:
            state['writes']+=1; state['maxw']=max(state['maxw'],cnt)
            if lba+cnt>DISK: st=1
            else: store(lba,bytes(data))
        elif op==0x25: log('erase',lba,cnt)
        elif op==0xff: log('reset',cbw[16],{k:v for k,v in state.items() if k!='stream'},'expected',sum(-(-p[3]//SECT)*SECT for p in PARTS)); report()
        else: st=1; log('unknown op',hex(op))
        msgs.append(b'USBS'+cbw[4:8]+res+bytes([st])); cbw=None
    while True:
        h=recvn(c,48); cmd,seq,devid,dirn,ep=struct.unpack('>IIIII',h[:20])
        if cmd==2:
            un,=struct.unpack('>I',h[20:24]); pend[:]=[p for p in pend if p[0]!=un]; c.sendall(struct.pack('>IIIIIi',4,seq,0,0,0,-104)+b'\0'*24); continue
        flags,n=struct.unpack('>Ii',h[20:28]); setup=h[40:48]
        body=recvn(c,n) if dirn==0 and n>0 else b''
        if ep==0:
            rt,rq,val,idx,ln=struct.unpack('<BBHHH',setup)
            if rt==0x80 and rq==6:
                t=val>>8
                if t==1: ret(seq,0,desc()[:ln])
                elif t==2: ret(seq,0,CFG[:ln])
                elif t==3: s=b'\x04\x03\x09\x04' if val&255==0 else (lambda x:bytes([len(x)+2,3])+x)('Rockchip'.encode('utf-16le')); ret(seq,0,s[:ln])
                else: ret(seq,-32)
            elif rt==0x40 and rq==0x0c and idx in(0x471,0x472):
                if state['booted'] or len(body)>4096: ret(seq,-32); log('stall boot'); continue
                state['stream'].setdefault(idx,bytearray()).extend(body); ret(seq,0,b'',len(body))
                if len(body)<4096:
                    b=bytes(state['stream'].pop(idx)); log('boot',hex(idx),len(b),b[:4].hex(),'crc',b[-2:].hex())
                    if idx==0x472:
                        state['booted']=True; time.sleep(.3); return 'replug'
            elif rt==0x02 and rq==1: ret(seq,0)
            else: ret(seq,0,b'',0) if dirn==0 else ret(seq,0,b'\0'*min(ln,2))
        elif dirn==0:
            if not state['booted']: log('bulk in maskrom!'); ret(seq,-32); continue
            if cbw is None:
                assert len(body)==31 and body[:4]==b'USBC',body[:40]
                cbw=body; data=bytearray(); ret(seq,0,b'',len(body)); need,=struct.unpack('<I',cbw[8:12])
                if cbw[15]!=0x15: run()
            else:
                data+=body; ret(seq,0,b'',len(body))
                if len(data)>=need: run()
            pump()
        else: pend.append((seq,n)); pump()
s=socket.socket(); s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1); s.bind(('127.0.0.1',3240)); s.listen(4); log('ready')
while True:
    c,_=s.accept(); c.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
    try:
        ver,code,st=struct.unpack('>HHI',recvn(c,8))
        if code==0x8005: c.sendall(struct.pack('>HHII',0x0111,5,0,1)+devrec()+bytes([0xFF,6,5,0])); c.close(); continue
        recvn(c,32); c.sendall(struct.pack('>HHI',0x0111,3,0)+devrec()); log('attached, booted =',state['booted'])
        r=serve(c); log('end',r)
    except (EOFError,ConnectionError,OSError) as e: log('gone',repr(e))
    c.close()
