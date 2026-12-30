// Writes what ShapeDiagramBrowserTest asks of each frame, two lines a frame, before the page has
// loaded for --dump-dom.
addEventListener('load', function () {
  var lines = [];
  document.querySelectorAll('iframe').forEach(function (frame) {
    var page = frame.contentDocument;
    var view = frame.contentWindow;
    var root = page.documentElement;
    var scroll = page.querySelector('.scroll');
    lines.push(
      frame.title + ': page scrolls ' + (root.scrollWidth > root.clientWidth) +
      ', container scrolls ' + (scroll.scrollWidth > scroll.clientWidth));

    var sizes = new Set();
    var outside = 0;
    var scales = new Set();
    page.querySelectorAll('.kind-shape svg text').forEach(function (text) {
      sizes.add(view.getComputedStyle(text).fontSize);
      scales.add(text.getScreenCTM().a);
      var rect = text.parentNode.querySelector('rect');
      if (!rect) return;
      var a = text.getBBox();
      var b = rect.getBBox();
      if (a.x < b.x || a.y < b.y || a.x + a.width > b.x + b.width ||
          a.y + a.height > b.y + b.height) outside++;
    });
    var line = view.getComputedStyle(page.querySelector('.kind-shape .throws path')).stroke;
    var head = view.getComputedStyle(page.querySelector('#cause-throws path')).fill;
    lines.push(
      'text ' + Array.from(sizes).sort().join(' ') + ', scale ' + Array.from(scales).join(' ') +
      ', texts outside ' + outside + ', failed on the arrowhead ' + (line === head));
  });
  var pre = document.createElement('pre');
  pre.id = 'seen';
  pre.textContent = lines.join('\n');
  document.body.appendChild(pre);
});
