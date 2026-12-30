// Writes what DurationHistogramBrowserTest asks of each frame, one line a frame, before the page
// has loaded for --dump-dom.
addEventListener('load', function () {
  var lines = [];
  document.querySelectorAll('iframe').forEach(function (frame) {
    var page = frame.contentDocument;
    var view = frame.contentWindow;
    var root = page.documentElement;
    var sizes = new Set();
    var over = 0;
    var outside = 0;
    var hit = 0;
    var bars = 0;
    var figures = page.querySelectorAll('.kind-times');
    figures.forEach(function (figure) {
      var svg = figure.querySelector('svg');
      var all = svg.getBoundingClientRect();
      var texts = Array.from(svg.querySelectorAll('text'), function (text) {
        sizes.add(view.getComputedStyle(text).fontSize);
        return text.getBoundingClientRect();
      });
      texts.forEach(function (a, i) {
        if (a.left < all.left || a.right > all.right || a.top < all.top ||
            a.bottom > all.bottom) outside++;
        texts.slice(i + 1).forEach(function (b) {
          if (a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom) over++;
        });
      });
      // The top of a bar's column is hit, however low the bar is
      figure.scrollIntoView();
      svg.querySelectorAll('.hit').forEach(function (column) {
        var c = column.getBoundingClientRect();
        var at = page.elementFromPoint((c.left + c.right) / 2, c.top + 1);
        bars++;
        if (at && c.height === 60 && at.closest('a') === column.closest('a')) hit++;
      });
    });
    var hatched = view.getComputedStyle(page.querySelector('.kind-times .hatch')).fill;
    var stripe = view.getComputedStyle(page.querySelector('#clock-hatch line')).stroke;
    var striped = hatched.includes('#clock-hatch') &&
      stripe === view.getComputedStyle(page.body).backgroundColor;
    var label = view.getComputedStyle(page.querySelector('.kind-times .marks text'));
    var halo = label.paintOrder.startsWith('stroke') && label.strokeWidth === '3px' &&
      label.stroke === view.getComputedStyle(page.body).backgroundColor;
    // Neither can be made to happen here, so what the rules for them would reach
    var bar = page.querySelector('.kind-times a .hit');
    var rule = function (state) {
      return Array.from(page.styleSheets).some(function (sheet) {
        return Array.from(sheet.cssRules).some(function (r) {
          return r.selectorText && r.selectorText.includes(state) && r.style.length > 0 &&
            bar.matches(r.selectorText.replaceAll(state, ''));
        });
      });
    };
    lines.push(
      frame.title + ': ' + figures.length + ' figures, scrolls ' +
      (root.scrollWidth > root.clientWidth) + ', texts of ' + Array.from(sizes).join(' ') +
      ' over another ' + over + ', outside ' + outside + ', bars hit ' + hit + ' of ' + bars +
      ', stripes ' + striped + ', halo ' + halo +
      ', focus ' + rule(':focus-visible') + ', hover ' + rule(':hover'));
  });
  var pre = document.createElement('pre');
  pre.id = 'seen';
  pre.textContent = lines.join('\n');
  document.body.appendChild(pre);
});
