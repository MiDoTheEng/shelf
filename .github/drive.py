import subprocess as sp, re, time, glob, traceback
def sh(c): return sp.run(["adb","shell",c],capture_output=True,text=True).stdout
def dump():
    for _ in range(4):
        sh("uiautomator dump /sdcard/u.xml"); u=sh("cat /sdcard/u.xml").replace("&amp;","&")
        m=re.search(r'text="Close app"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',u)
        if not m: return u
        a=list(map(int,m.groups())); sh(f"input tap {(a[0]+a[2])//2} {(a[1]+a[3])//2}"); time.sleep(3)
    return u
def start(c,w=22):
    """opens the app, closes any emulator pop-up, and opens it again so the first picture is clean"""
    sh("settings put global hide_error_dialogs 1"); sh("logcat -c"); sh(f"am start -n {c}"); time.sleep(w); dump(); sh(f"am start -n {c}"); time.sleep(4)
def find(t,n=6):
    for _ in range(n):
        for x in re.findall(r"<node[^>]*>",dump()):
            m=re.search(r' text="([^"]*)"',x).group(1); d=re.search(r'content-desc="([^"]*)"',x).group(1)
            if t in m or t==d:
                a=list(map(int,re.search(r'bounds="\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]"',x).groups())); return (a[0]+a[2])//2,(a[1]+a[3])//2
        time.sleep(1)
    print("NOT FOUND",t); LOST.append(t); return None
LOST=[]
def tap(t,wait=2,n=6):
    p=find(t,n)
    if p: sh(f"input tap {p[0]} {p[1]}")
    time.sleep(wait); return p
def shot(n): open(f"out/{n}.png","wb").write(sp.run(["adb","exec-out","screencap","-p"],capture_output=True).stdout)
def back(w=2): sh("input keyevent 4"); time.sleep(w)
def swipe(): sh("input swipe 540 1800 540 600 400"); time.sleep(1.5)
def end(P):
    open("out/log.txt","w").write("LOST %s\n"%LOST+sh("logcat -d -b crash")+"\npid "+sh(f"pidof {P}"))

P="com.shelf.reader"
try:
    print(sp.run(["adb","install","-r"]+glob.glob("app/build/outputs/apk/release/*.apk"),capture_output=True,text=True))
    for q in ("CAMERA","RECORD_AUDIO","READ_MEDIA_IMAGES","READ_MEDIA_VIDEO","POST_NOTIFICATIONS","ACCESS_FINE_LOCATION"): sh(f"pm grant {P} android.permission.{q}")
    sp.run(["adb","root"]); time.sleep(6)
    def pdf(name):
        o=["<</Type/Catalog/Pages 2 0 R>>","<</Type/Pages/Kids[%s]/Count 5>>"%" ".join(f"{i} 0 R" for i in range(4,9)),"<</Type/Font/Subtype/Type1/BaseFont/Times-Roman>>"]
        o+=[f"<</Type/Page/Parent 2 0 R/MediaBox[0 0 400 600]/Resources<</Font<</F 3 0 R>>>>/Contents {i+5} 0 R>>" for i in range(4,9)]
        for i in range(5):
            c=f"BT /F 26 Tf 40 480 Td ({name}) Tj 0 -60 Td /F 14 Tf (Page {i+1} of a quiet little test book.) Tj ET"; o.append(f"<</Length {len(c)}>>stream\n{c}\nendstream")
        b="%PDF-1.4\n"; off=[]
        for i,x in enumerate(o): off.append(len(b)); b+=f"{i+1} 0 obj{x}endobj\n"
        x=len(b); b+=f"xref\n0 {len(o)+1}\n0000000000 65535 f \n"+"".join("%010d 00000 n \n"%k for k in off)+f"trailer<</Size {len(o)+1}/Root 1 0 R>>\nstartxref\n{x}\n%%EOF"
        fn="/tmp/"+name.replace(" ","_")+".pdf"; open(fn,"w").write(b); sp.run(["adb","push",fn,"/sdcard/Download/"]); return fn.split("/")[-1]
    names=[pdf(n) for n in ("The Quiet Garden","Water Hammer","Letters Home","Small Rivers","A Desert Year")]
    start("com.shelf.reader/.MainActivity"); shot("01-empty")
    sh("content call --uri content://media --method scan_volume --arg external_primary"); time.sleep(5)
    D=f"/data/data/{P}/files"; own=sh(f"stat -c %u:%g /data/data/{P}").strip(); sh(f"mkdir -p {D}")
    for n in names:
        sh(f"cp /sdcard/Download/{n} {D}/{n}; chown {own} {D}/{n}; chmod 644 {D}/{n}; restorecon -R {D}")
        sh(f"am start -n {P}/.MainActivity -a android.intent.action.VIEW -t application/pdf -d file://{D}/{n}"); time.sleep(8); shot("02-reader"); sh("input tap 540 1200"); time.sleep(2); shot("02b-reader"); back(2); back(3); sh(f"am start -n {P}/.MainActivity"); time.sleep(3)
    shot("03-home"); swipe(); shot("04-home2")
    for a in ("Progress","Pick","Music","XQueue","Words","Quotes"):
        sh(f"am start -n {P}/.{a}Activity"); time.sleep(4); shot("05-"+a); back(2)
    print(dump()[:1500])
except Exception: traceback.print_exc(); shot("99-stuck")
end(P)
