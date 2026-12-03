# Own-ship reconcile under latency: joiner predicts its ship, host flies it from received controls,
# joiner compares host's report with its own past (seqClock+ackAge) and pulls. Mirrors WingmanClientPlugin.
import math, random, sys
def run(rtt=0.06, jit=0.005, steady=False, cap=0.08, stale=0.5, seed=1, T=60, slackfix=None, tcp=True, loss=0.0, knocks=False, ACC=120, MAXV=180, gate0=60, rich=False, hold=0.0, spike=0.0):
    R=random.Random(seed); dt=1/60
    TURN=90; DECEL=120
    class S:
        def __init__(s): s.x=0;s.y=0;s.vx=0;s.vy=0;s.f=0
    def step(s,thrust,face,amt):
        d=((face-s.f+540)%360)-180; m=TURN*amt
        s.f+= max(-m,min(m,d))
        th,st=(thrust if isinstance(thrust,tuple) else ((1 if thrust else 0),0))
        if th or st:
            a=math.radians(s.f); s.vx+=(math.cos(a)*th-math.sin(a)*st)*ACC*amt; s.vy+=(math.sin(a)*th+math.cos(a)*st)*ACC*amt
        sp=math.hypot(s.vx,s.vy)
        if sp>MAXV: s.vx*=MAXV/sp; s.vy*=MAXV/sp
        s.x+=s.vx*amt; s.y+=s.vy*amt
    def decel(s,amt):
        sp=math.hypot(s.vx,s.vy)
        if sp>0: k=max(0,sp-DECEL*amt)/sp; s.vx*=k; s.vy*=k
        s.x+=s.vx*amt; s.y+=s.vy*amt
    J=S(); H=S()
    oneway=rtt/2
    def delay(): return oneway+ (R.expovariate(1/jit) if jit>0 else 0) + (R.uniform(0.2,0.6) if spike and R.random()<spike else 0)
    # player: thrust toggles, target heading wanders
    thrust=False; nextT=0; face=0; nextF=0
    seq=0; seqClock={}; sends=[]  # (arrive, seq, sendt, thrust, face)
    lastArr=0; lastSent=None; lastSendT=-1
    hostIn=None; applied=-1; since=0; recvAt=-9
    snaps=[]; lastSnapArr=0; nextSnap=0
    past=[]  # (t,x,y)
    corr=[]; reversals=0; lastSign=None; errs=[]
    queue=[]; base=None; delayb=0.0; samples=[]; kp=None; kn=[0]; krev=[0]; lastK=[]
    t=0.0
    while t<T:
        # player
        if t>=nextT:
            thrust=(R.choice([-1,0,1,1]),R.choice([-1,0,0,1])) if rich else (not thrust); nextT=t+R.uniform(0.15,1.2)
        if t>=nextF: face=R.uniform(-180,180); nextF=t+R.uniform(0.5,2.0)
        # joiner ship (local, immediate)
        step(J,thrust,face,dt)
        past.append((t,J.x,J.y,J.vx,J.vy));
        if len(past)>256: past.pop(0)
        # send controls: edge now, else 30/s if facing changed, floor 15/s
        cur=(thrust, round(J.f,1))
        edge= lastSent is None or cur[0]!=lastSent[0]
        due = (t-lastSendT)>=1/15-0.006 or ((t-lastSendT)>=1/30-0.003 and cur!=lastSent)
        if edge or due:
            seq+=1; seqClock[seq]=t; lastSent=cur; lastSendT=t
            if R.random()>=loss:
                arr=t+delay()
                if tcp: arr=max(arr,lastArr); lastArr=arr
                sends.append((arr,seq,t,thrust,J.f))
        # host receives
        arrived=[s for s in sends if s[0]<=t]; sends=[s for s in sends if s[0]>t]
        for a in arrived:
            if steady:
                off=a[0]-a[2]; samples.append((a[0],off)); base=off if base is None else min(base,off)
                queue.append(a); queue.sort(key=lambda q:q[1])
            else:
                if hostIn is None or a[1]>hostIn[1]: hostIn=a; recvAt=t
        if steady and queue:
            samples=[s for s in samples if t-s[0]<2]
            lates=sorted(max(0,s[1]-base) for s in samples) or [0]
            want=min(cap, lates[min(len(lates)-1,int(math.ceil(len(lates)*0.9))-1)]+0.004)
            delayb = min(want,delayb+0.004) if want>delayb else max(want,delayb-0.001)
            first=queue[0]; due=first[2]+base+delayb
            if due<=t:
                behind=t-due; take=1
                if behind>delayb+0.1:
                    while take<len(queue) and queue[take][2]+base+delayb<=t: take+=1
                elif behind>0.034 and len(queue)>1 and queue[1][2]+base+delayb<=t: take=2
                it=queue[take-1]; del queue[:take]; hostIn=it; recvAt=t
        # host flies
        if hostIn is not None:
            if hostIn[1]!=applied: applied=hostIn[1]; since=0
            since+=dt
            if t-recvAt>stale: decel(H,dt)
            else: step(H,hostIn[3],hostIn[4],dt)
        # host snapshots 30/s
        if t>=nextSnap and applied>=0:
            nextSnap+=1/30
            arr=t+delay()
            if tcp: arr=max(arr,lastSnapArr); lastSnapArr=arr
            snaps.append((arr,H.x,H.y,math.hypot(H.vx,H.vy),applied,since,H.vx,H.vy))
        got=[s for s in snaps if s[0]<=t]; snaps=[s for s in snaps if s[0]>t]
        if got:
            s=got[-1]
            when=seqClock[s[4]]+s[5]
            if past and when>=past[0][0]:
                x,y,vx,vy=past[-1][1],past[-1][2],past[-1][3],past[-1][4]
                for i in range(len(past)-1,0,-1):
                    b=past[i];a=past[i-1]
                    if when>b[0]: break
                    if when<a[0]: continue
                    f=(when-a[0])/max(1e-9,b[0]-a[0]); x=a[1]+(b[1]-a[1])*f; y=a[2]+(b[2]-a[2])*f; vx=a[3]+(b[3]-a[3])*f; vy=a[4]+(b[4]-a[4])*f; break
                if knocks:
                    dvx=s[6]-vx; dvy=s[7]-vy; gate=gate0+0.15*ACC
                    if dvx*dvx+dvy*dvy>gate*gate:
                        if kp is not None and dvx*kp[0]+dvy*kp[1] > 0.5*math.hypot(dvx,dvy)*math.hypot(*kp) and t-kp[2]>=hold:
                            if lastK and t-lastK[0]<1 and dvx*lastK[1]+dvy*lastK[2]<0: krev[0]+=1
                            lastK[:]=[t,dvx,dvy]
                            J.vx+=dvx; J.vy+=dvy; past=[(p[0],p[1],p[2],p[3]+dvx,p[4]+dvy) for p in past]; kn[0]+=1; kp=None
                        elif kp is None or dvx*kp[0]+dvy*kp[1] <= 0.5*math.hypot(dvx,dvy)*math.hypot(kp[0],kp[1]): kp=(dvx,dvy,t)
                    else: kp=None
                dx=s[1]-x; dy=s[2]-y; err=math.hypot(dx,dy); errs.append(err)
                slack=3+s[3]*0.02
                if slackfix: slack=slackfix(slack,errs)
                if err>slack:
                    over=err-slack; pull=min(1,dt*(4+min(8,over/25)))*(over/err)
                    sx=dx*pull; sy=dy*pull
                    J.x+=sx; J.y+=sy; past=[(p[0],p[1]+sx,p[2]+sy,p[3],p[4]) for p in past]
                    corr.append(math.hypot(sx,sy))
                    # back-and-forth: correction direction vs previous
                    ang=math.atan2(sy,sx)
                    if lastSign is not None and math.cos(ang-lastSign)<-0.5: reversals+=1
                    lastSign=ang
        t+=dt
    errs.sort()
    return dict(avg=round(sum(errs)/max(1,len(errs)),1), p95=round(errs[int(len(errs)*0.95)] if errs else 0,1), moved=round(sum(corr)/T,1), reversals=round(reversals/T,2), knocks=round(kn[0]/T,2), krev=round(krev[0]/T,2))
if __name__=='__main__':
    for name,kw in [('60ms good',dict(rtt=0.06,jit=0.005)),('300ms jit20',dict(rtt=0.3,jit=0.02)),('300ms jit60',dict(rtt=0.3,jit=0.06)),
                    ('300ms jit60 steady',dict(rtt=0.3,jit=0.06,steady=True)),('300ms jit150 steady',dict(rtt=0.3,jit=0.15,steady=True)),
                    ('300ms jit150',dict(rtt=0.3,jit=0.15)),('300ms jit150 steady cap250',dict(rtt=0.3,jit=0.15,steady=True,cap=0.25))]:
        print(name.ljust(28), run(**kw))
