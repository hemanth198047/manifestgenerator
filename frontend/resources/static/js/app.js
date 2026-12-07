// Optional conveniences only; the application works without JavaScript except file loading and the sample button.
document.addEventListener('DOMContentLoaded', function () {
  var area = document.getElementById('manifest');
  var file = document.getElementById('file');
  var sample = document.getElementById('loadSample');
  if (file && area) {
    file.addEventListener('change', function () {
      var f = file.files[0];
      if (!f) { return; }
      var reader = new FileReader();
      reader.onload = function () { area.value = reader.result; };
      reader.readAsText(f, 'UTF-8');
    });
  }
  if (sample && area) {
    sample.addEventListener('click', function () {
      fetch('/static/samples/sample-manifest.json')
        .then(function (r) { return r.text(); })
        .then(function (t) { area.value = t; });
    });
  }

  var holder = document.getElementById('sources');
  var files = document.getElementById('sourceFiles');
  var samples = document.getElementById('loadSampleSources');
  var binary = /\.(xlsx|xlsm|xls|docx|pdf)$/i;
  function toBase64(buffer) {
    var bytes = new Uint8Array(buffer), chunks = [], step = 0x8000;
    for (var i = 0; i < bytes.length; i += step) {
      chunks.push(String.fromCharCode.apply(null, bytes.subarray(i, i + step)));
    }
    return btoa(chunks.join(''));
  }
  function addSource(name, text, base64) {
    var blocks = holder.querySelectorAll('.source');
    for (var i = 0; i < blocks.length; i++) {
      var n = blocks[i].querySelector('input[name=name]').value;
      var t = blocks[i].querySelector('[name=text]').value;
      if (n === '' && t === '') { holder.removeChild(blocks[i]); }
    }
    var div = document.createElement('div');
    div.className = 'source';
    var input = document.createElement('input');
    input.name = 'name';
    input.value = name;
    div.appendChild(input);
    var textField;
    if (base64) {
      textField = document.createElement('input');
      textField.type = 'hidden';
      var note = document.createElement('span');
      note.className = 'muted';
      note.textContent = 'Binary file (' + Math.floor(base64.length * 3 / 4) + ' bytes)';
      textField.name = 'text';
      textField.value = '';
      div.appendChild(textField);
      div.appendChild(note);
    } else {
      textField = document.createElement('textarea');
      textField.name = 'text';
      textField.rows = 8;
      textField.spellcheck = false;
      textField.value = text;
      div.appendChild(textField);
    }
    var data = document.createElement('input');
    data.type = 'hidden';
    data.name = 'data';
    data.value = base64 || '';
    div.appendChild(data);
    holder.appendChild(div);
  }
  if (holder && files) {
    files.addEventListener('change', function () {
      Array.prototype.forEach.call(files.files, function (f) {
        var reader = new FileReader();
        if (binary.test(f.name)) {
          reader.onload = function () { addSource(f.name, '', toBase64(reader.result)); };
          reader.readAsArrayBuffer(f);
        } else {
          reader.onload = function () { addSource(f.name, reader.result, ''); };
          reader.readAsText(f, 'UTF-8');
        }
      });
    });
  }
  if (holder && samples) {
    samples.addEventListener('click', function () {
      ['sample-schema.sql', 'sample-dictionary.csv', 'sample-notes.md', 'sample-openapi.json'].forEach(function (n) {
        fetch('/static/samples/' + n).then(function (r) { return r.text(); }).then(function (t) { addSource(n, t, ''); });
      });
    });
  }

  var copy = document.getElementById('copyBtn');
  var preview = document.getElementById('previewText');
  if (copy && preview && navigator.clipboard) {
    copy.addEventListener('click', function () {
      navigator.clipboard.writeText(preview.textContent).then(function () { copy.textContent = 'Copied'; });
    });
  }
  var baselineFile = document.getElementById('baselineFile');
  var baselineText = document.getElementById('baselineText');
  if (baselineFile && baselineText) {
    baselineFile.addEventListener('change', function () {
      var f = baselineFile.files[0];
      if (!f) { return; }
      var name = document.getElementById('baselineName');
      if (name) { name.value = f.name; }
      var reader = new FileReader();
      reader.onload = function () { baselineText.value = reader.result; };
      reader.readAsText(f, 'UTF-8');
    });
  }
  var defFile = document.getElementById('defFile');
  var defText = document.getElementById('defText');
  if (defFile && defText) {
    defFile.addEventListener('change', function () {
      var f = defFile.files[0];
      if (!f) { return; }
      var name = document.getElementById('defName');
      if (name) { name.value = f.name; }
      var reader = new FileReader();
      reader.onload = function () { defText.value = reader.result; };
      reader.readAsText(f, 'UTF-8');
    });
  }
  var fillers = document.querySelectorAll('input[data-fill]');
  Array.prototype.forEach.call(fillers, function (input) {
    input.addEventListener('change', function () {
      var f = input.files[0];
      var target = document.getElementById(input.getAttribute('data-fill'));
      if (!f || !target) { return; }
      var reader = new FileReader();
      reader.onload = function () { target.value = reader.result; };
      reader.readAsText(f, 'UTF-8');
    });
  });
  var projectFile = document.getElementById('projectFile');
  var projectText = document.getElementById('projectText');
  if (projectFile && projectText) {
    projectFile.addEventListener('change', function () {
      var f = projectFile.files[0];
      if (!f) { return; }
      var reader = new FileReader();
      reader.onload = function () { projectText.value = reader.result; };
      reader.readAsText(f, 'UTF-8');
    });
  }

  // "Select all" boxes: data-all="group" toggles every checkbox with data-group="group"; unticking one clears the select-all box.
  // Without JavaScript the select-all box itself is sent and the server applies it to every row.
  Array.prototype.forEach.call(document.querySelectorAll('input[data-all]'), function (all) {
    var group = all.getAttribute('data-all');
    var items = document.querySelectorAll('input[data-group="' + group + '"]');
    all.addEventListener('change', function () {
      Array.prototype.forEach.call(items, function (i) { i.checked = all.checked; });
    });
    Array.prototype.forEach.call(items, function (i) {
      i.addEventListener('change', function () { if (!i.checked) { all.checked = false; } });
    });
  });

  // Moving to another wizard page saves the form on this page first (the server then continues to the page asked for).
  // Without JavaScript the links simply navigate and the Save buttons still work.
  var saveForm = document.querySelector('form[data-save]');
  if (saveForm) {
    Array.prototype.forEach.call(document.querySelectorAll('.wizard-steps a, .wizard-tools a[href^="/wizard/"], a[data-next]'), function (link) {
      var target = link.getAttribute('href');
      if (!/^\/wizard\/([1-6]|trace)$/.test(target)) { return; }
      link.addEventListener('click', function (ev) {
        if (ev.ctrlKey || ev.metaKey || ev.shiftKey || ev.button !== 0) { return; }
        ev.preventDefault();
        var hidden = saveForm.querySelector('input[name=next]');
        if (!hidden) {
          hidden = document.createElement('input');
          hidden.type = 'hidden';
          hidden.name = 'next';
          saveForm.appendChild(hidden);
        }
        hidden.value = target;
        saveForm.submit();
      });
    });
  }
});
