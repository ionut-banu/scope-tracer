// Runs in headless Chrome inside a real report, after TaskClick.script has been installed and a
// stub window.cefQuery collects what it sends into window.__sent (TimelineClickBrowserTest, #235).
// Every scenario dispatches click events at real elements of the report and records what was sent;
// the result is written as JSON into a pre element, #timeline-click-result, for the test to read from
// --dump-dom. Nothing here decides pass or fail: the test does.
(function () {
  var out = {};

  function click(el, init) {
    init = init || {};
    window.__sent.length = 0;
    el.dispatchEvent(
      new MouseEvent('click', {
        bubbles: true,
        cancelable: true,
        button: init.button === undefined ? 0 : init.button,
        detail: init.detail === undefined ? 1 : init.detail,
      })
    );
    return window.__sent.splice(0);
  }

  function pick(selector) {
    var el = document.querySelector(selector);
    if (!el) throw new Error('the report has nothing matching ' + selector);
    return el;
  }

  function ids(el) {
    return el.getAttribute('data-scope-id') + ':' + el.getAttribute('data-task-id');
  }

  // A target inside a task row, so that a wrongly matching closest() would send a message.
  function inFirstRow(html) {
    var cell = pick('tr[data-scope-id][data-task-id] td:last-child');
    var holder = document.createElement('span');
    holder.innerHTML = html;
    cell.appendChild(holder);
    return holder.firstElementChild;
  }

  try {
    // what is sent for the bar, the row and a nested-scope bar
    var bar = pick('svg.timeline svg[data-scope-id][data-task-id]');
    out.bar = { expected: ids(bar), sent: click(bar.querySelector('rect')) };
    var row = pick('tr[data-scope-id][data-task-id]');
    out.rowCell = { expected: ids(row), sent: click(row.querySelector('td')) };
    out.rowItself = { expected: ids(row), sent: click(row) };
    var nestedBar = document.querySelector('details.tree-scope svg[data-scope-id][data-task-id]');
    if (nestedBar) {
      out.nestedBar = { expected: ids(nestedBar), sent: click(nestedBar.querySelector('rect')) };
    }

    // nothing is sent inside a link, a button, a form control, a summary or a stack trace
    var excluded = {};
    excluded.link = click(inFirstRow('<a href="#x">link</a>'));
    excluded.reportLink = click(pick('a.anchor-link, a[href^="#"]'));
    excluded.button = click(inFirstRow('<button type="button">b</button>'));
    excluded.input = click(inFirstRow('<input>'));
    excluded.label = click(inFirstRow('<label>l</label>'));
    excluded.select = click(inFirstRow('<select><option>o</option></select>'));
    excluded.textarea = click(inFirstRow('<textarea></textarea>'));
    excluded.summary = click(inFirstRow('<details><summary>s</summary></details>').firstElementChild);
    excluded.childOfLink = click(inFirstRow('<a href="#x"><span>deep</span></a>').firstElementChild);
    var stack = document.querySelector('details.stack-trace');
    if (stack) {
      excluded.stackTraceSummary = click(stack.querySelector('summary'));
      excluded.stackTraceBody = click(stack.querySelector('.stack-trace-body') || stack);
      out.stackTraceIsInATaskRow = !!stack.closest('[data-scope-id][data-task-id]');
    }
    out.excluded = excluded;

    // a click that ends a text selection is left to the page; the same click without one is sent
    var cell = pick('tr[data-scope-id][data-task-id] td:nth-child(2)');
    var range = document.createRange();
    range.selectNodeContents(cell);
    var selection = window.getSelection();
    selection.removeAllRanges();
    selection.addRange(range);
    out.selectedText = { selected: !selection.isCollapsed, sent: click(cell) };
    selection.removeAllRanges();
    out.afterSelection = { expected: ids(row), sent: click(cell) };

    // elements without both ids, and clicks that are not the primary button on an element
    var unmarked = {};
    unmarked.timeline = click(pick('svg.timeline'));
    unmarked.axisLabel = click(pick('svg.timeline .tick-label'));
    unmarked.scopeMeta = click(pick('.scope-meta'));
    var label = document.querySelector('.tree-label'); // a report with nested scopes has a tree
    if (label) unmarked.treeLabel = click(label);
    var onlyScope = document.createElement('div');
    onlyScope.setAttribute('data-scope-id', '1');
    document.body.appendChild(onlyScope);
    unmarked.onlyScopeId = click(onlyScope);
    var onlyTask = document.createElement('div');
    onlyTask.setAttribute('data-task-id', '1');
    document.body.appendChild(onlyTask);
    unmarked.onlyTaskId = click(onlyTask);
    unmarked.document = click(document);
    unmarked.middleButton = click(bar.querySelector('rect'), { button: 1 });
    out.unmarked = unmarked;

    // a double click is two click events, detail 1 and 2: one message in all
    var first = click(bar.querySelector('rect'), { detail: 1 });
    var second = click(bar.querySelector('rect'), { detail: 2 });
    out.doubleClick = { expected: ids(bar), sent: first.concat(second) };
  } catch (e) {
    out.error = String(e && e.stack ? e.stack : e);
  }

  var pre = document.createElement('pre');
  pre.id = 'timeline-click-result';
  pre.textContent = JSON.stringify(out);
  document.body.appendChild(pre);
})();
