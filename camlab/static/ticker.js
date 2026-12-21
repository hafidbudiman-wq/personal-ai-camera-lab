// Worker timer: less throttled than setTimeout on a hidden page.
let timer = null;
onmessage = (e) => {
  if (timer) clearInterval(timer);
  timer = null;
  if (e.data && e.data.interval) timer = setInterval(() => postMessage(Date.now()), e.data.interval);
};
