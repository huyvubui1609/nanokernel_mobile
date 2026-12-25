// window.NanoKernel is provided by the host (see nanokernel_bridge.d.ts in :nanokernel-bridge).
NanoKernel.invoke('Device.getInfo').then(
  (info) => { document.getElementById('device').textContent = 'Android ' + info.osVersion + ', kernel ' + info.kernelVersion; },
  (err) => { document.getElementById('device').textContent = 'Bridge error ' + err.code + ': ' + err.message; }
);
