"""Run bounded recipe combinations on a locally built ciadpi binary. Loopback only."""
import argparse, itertools, pathlib, socket, subprocess, time
args=argparse.ArgumentParser()
args.add_argument("engine",type=pathlib.Path)
args.add_argument("bundled",type=pathlib.Path)
a=args.parse_args()
bundled=set(a.bundled.read_text().splitlines())
recipes=[f"{family}{pos}{anchor} -a1" for family,pos,anchor in itertools.product(("-s","-d","-r"),range(1,9),("", "+s"))]
ok=[]; failed=[]
for recipe in recipes:
 with socket.socket() as s:
  s.bind(('127.0.0.1',0));port=s.getsockname()[1]
 process=subprocess.Popen([str(a.engine.resolve()),"-i","127.0.0.1","-p",str(port),*recipe.split()],stdout=subprocess.DEVNULL,stderr=subprocess.PIPE)
 try:
  for _ in range(10):
   try:
    with socket.create_connection(('127.0.0.1',port),timeout=.3) as client:
     client.settimeout(.5);client.sendall(b'\x05\x01\x00')
     if client.recv(2)!=b'\x05\x00':raise RuntimeError('invalid hello')
    ok.append(recipe);break
   except ConnectionRefusedError:
    if process.poll() is not None: raise RuntimeError(f'exit {process.returncode}')
    time.sleep(.025)
  else:raise RuntimeError('timeout')
 except Exception as e:failed.append([recipe,str(e)])
 finally:
  if process.poll() is None:process.terminate()
  try: process.wait(timeout=2)
  except subprocess.TimeoutExpired: process.kill();process.wait(timeout=2)
print('recipe domain:',len(recipes),'loopback SOCKS5 handshake:',len(ok),'new vs bundled:',len(set(recipes)-bundled),'failed:',failed)
assert not failed
