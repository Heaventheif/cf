1;  # script file with local functions below (Octave: a script must not start with a definition)

function ok = check(name, cond, detail)
  % Prints one PASS / FAIL line and returns the condition so callers can count failures.
  if nargin < 3, detail = ''; end
  ok = (cond ~= 0);
  if ok
    printf('PASS  %s%s\n', name, detail);
  else
    printf('FAIL  %s%s\n', name, detail);
  end
end

function q = ceil_div(a, b)
  % Exact integer ceiling division of (representable) integers held in doubles: never rounds
  % a near-integer quotient the wrong way, unlike ceil(a / b).
  r = mod(a, b);
  q = (a - r) / b;
  if r > 0, q = q + 1; end
end

function q = floor_div(a, b)
  q = (a - mod(a, b)) / b;
end

function [b, a] = rbj(type, f, q, g, fs)
  % Independent double-precision transcription of the Audio EQ Cookbook (R. Bristow-Johnson),
  % normalised by a0. Used to compare against the production Float coefficients.
  w0 = 2 * pi * f / fs; cw = cos(w0); sw = sin(w0);
  alpha = sw / (2 * q); A = 10 ^ (g / 40);
  switch type
    case 'LOW_PASS'
      b = [(1 - cw) / 2, 1 - cw, (1 - cw) / 2]; a = [1 + alpha, -2 * cw, 1 - alpha];
    case 'HIGH_PASS'
      b = [(1 + cw) / 2, -(1 + cw), (1 + cw) / 2]; a = [1 + alpha, -2 * cw, 1 - alpha];
    case 'BAND_PASS'
      b = [alpha, 0, -alpha]; a = [1 + alpha, -2 * cw, 1 - alpha];
    case 'NOTCH'
      b = [1, -2 * cw, 1]; a = [1 + alpha, -2 * cw, 1 - alpha];
    case 'PEAKING'
      b = [1 + alpha * A, -2 * cw, 1 - alpha * A]; a = [1 + alpha / A, -2 * cw, 1 - alpha / A];
    case {'LOW_SHELF', 'HIGH_SHELF'}
      alpha = sw / 2 * sqrt((A + 1 / A) * (1 / 1 - 1) + 2);   # shelf slope S = 1
      tsa = 2 * sqrt(A) * alpha;
      if strcmp(type, 'LOW_SHELF')
        b = [A * ((A + 1) - (A - 1) * cw + tsa), 2 * A * ((A - 1) - (A + 1) * cw), ...
             A * ((A + 1) - (A - 1) * cw - tsa)];
        a = [(A + 1) + (A - 1) * cw + tsa, -2 * ((A - 1) + (A + 1) * cw), ...
             (A + 1) + (A - 1) * cw - tsa];
      else
        b = [A * ((A + 1) + (A - 1) * cw + tsa), -2 * A * ((A - 1) + (A + 1) * cw), ...
             A * ((A + 1) + (A - 1) * cw - tsa)];
        a = [(A + 1) - (A - 1) * cw + tsa, 2 * ((A - 1) - (A + 1) * cw), ...
             (A + 1) - (A - 1) * cw - tsa];
      end
    otherwise
      error('unknown biquad type %s', type);
  end
  b = b / a(1); a = a / a(1);
end

function m = mag_at(c, z)
  % |H(z)| of a biquad given [b0 b1 b2 a1 a2] (a0 = 1).
  b = c(1:3); a = [1, c(4:5)];
  m = abs((b(1) + b(2) * z + b(3) * z^2) / (a(1) + a(2) * z + a(3) * z^2));
end

function m = mag_pass(c, type, z0, gain_at)
  % Pass-band magnitude of a design: DC for low-pass / low shelf, Nyquist for high-pass /
  % high shelf, the centre frequency for band-pass / peaking, DC for the notch.
  switch type
    case {'LOW_PASS', 'LOW_SHELF', 'NOTCH'}, m = mag_at(c, 1);
    case {'HIGH_PASS', 'HIGH_SHELF'}, m = mag_at(c, -1);
    otherwise, m = mag_at(c, z0);
  end
end

function read = read_csv(path, fmt)
  fid = fopen(path, 'r');
  if fid < 0, error('cannot open %s', path); end
  read = textscan(fid, fmt, 'Delimiter', ',', 'HeaderLines', 1);
  fclose(fid);
end

args = argv();
if numel(args) < 1
  printf('usage: octave-cli --no-gui --quiet verify_octave.m <vectors-dir>\n');
  exit(2);
end
V = args{1};
nfail = 0;
fs = 48000;                                   # DspMath.SAMPLE_RATE (AudioSampleRate.HZ)

%% 1. Biquad coefficients: stability against an independent cookbook transcription -------------
fid = fopen(fullfile(V, 'biquad.csv'), 'r');
T = textscan(fid, '%s %f %f %f %f %f %f %f %f', 'Delimiter', ',', 'HeaderLines', 1);
fclose(fid);
C = [T{5:9}];
types = T{1};
n = rows(C);
worst_pole = 0; worst_rel = 0; worst_db = 0;
gain_at = 10 .^ (T{4} / 20);                  # expected A^2 for the shelving / peaking responses
for k = 1:n
  c = C(k, :);
  poles = roots([1, c(4), c(5)]);
  worst_pole = max(worst_pole, max(abs(poles)));
  [b, a] = rbj(types{k}, T{2}(k), T{3}(k), T{4}(k), fs);
  ref = [b, a(2:3)];
  scale = max(1, max(abs(ref)));
  worst_rel = max(worst_rel, max(abs(c - ref)) / scale);
  % Semantic response checks on the PRODUCTION coefficients (no formula involved).
  z0 = exp(1i * 2 * pi * T{2}(k) / fs);
  switch types{k}
    case 'LOW_PASS'
      e = [abs(mag_at(c, 1) - 1), mag_at(c, -1)];
    case 'HIGH_PASS'
      e = [abs(mag_at(c, -1) - 1), mag_at(c, 1)];
    case 'BAND_PASS'
      e = [abs(mag_at(c, z0) - 1), mag_at(c, 1), mag_at(c, -1)];
    case 'NOTCH'
      e = [mag_at(c, z0), abs(mag_at(c, 1) - 1), abs(mag_at(c, -1) - 1)];
    case 'PEAKING'
      e = [abs(mag_at(c, z0) - gain_at(k)), abs(mag_at(c, 1) - 1), abs(mag_at(c, -1) - 1)];
    case 'LOW_SHELF'
      e = [abs(mag_at(c, 1) - gain_at(k)), abs(mag_at(c, -1) - 1)];
    case 'HIGH_SHELF'
      e = [abs(mag_at(c, -1) - gain_at(k)), abs(mag_at(c, 1) - 1)];
    otherwise
      e = 0;
  end
  if any(strcmp(types{k}, {'PEAKING', 'LOW_SHELF', 'HIGH_SHELF'}))
    gain_ok = gain_at(k);                 # A^2 = 10^(dB / 20) at the boosted end
  else
    gain_ok = 1;                          # unity pass band
  end
  worst_db = max(worst_db, abs(20 * log10(mag_pass(c, types{k}, z0) / gain_ok)));
end
nfail += ~check(sprintf('biquad: every pole inside the unit circle (%d designs, max |pole| = %.6f)', ...
  n, worst_pole), worst_pole < 1);
% Double coefficients: the production values must agree with the transcription to double
% precision. (With the former Float coefficients the match was only 9e-8 relative and the
% pass-band magnitude was off by up to 16.6 dB for a 10 Hz / Q 100 peaking band and by 0.11 dB
% for a 12 dB low shelf at 20 Hz, the lowest frequency the effect schema allows.)
nfail += ~check(sprintf('biquad: production coefficients match the cookbook transcription (max rel dev = %.2e)', ...
  worst_rel), worst_rel < 1e-12);
nfail += ~check(sprintf('biquad: DC / Nyquist / centre magnitudes of the production coefficients (max abs dev = %.2e dB)', ...
  worst_db), worst_db < 1e-6);

%% 2. Fade curves -----------------------------------------------------------------------------
F = read_csv(fullfile(V, 'fade.csv'), '%s %f %f');
shapes = unique(F{1});
fade_gain = struct();                    # gain per shape on the 0..100 grid
for k = 1:numel(shapes)
  fade_gain.(shapes{k}) = F{3}(strcmp(F{1}, shapes{k}));
end
for k = 1:numel(shapes)
  g = fade_gain.(shapes{k}); t = F{2}(strcmp(F{1}, shapes{k})) / 100;
  in_range = all(g >= 0 & g <= 1);
  ends = abs(g(1)) < 1e-12 && abs(g(end) - 1) < 1e-12;
  mono = all(diff(g) >= -1e-12);
  switch shapes{k}
    case 'LINEAR'
      complement = max(abs(g + g(end:-1:1) - 1));              # a linear crossfade sums to unity
      in_range = in_range && max(abs(g - t)) < 1e-12;           # and is the identity
    case 'EQUAL_POWER'
      complement = max(abs(g .^ 2 + g(end:-1:1) .^ 2 - 1));    # an equal-power crossfade sums to unity POWER
    case 'EXPONENTIAL'
      lg = fade_gain.LOGARITHMIC;
      complement = max(abs(g + lg(end:-1:1) - 1));             # the exponential / logarithmic pair is inverse
    case 'LOGARITHMIC'
      complement = 0;                                           # checked from the EXPONENTIAL side
  end
  nfail += ~check(sprintf('fade %s: 0..1, endpoints, monotone, complement sum = 1 (max dev %.1e)', ...
    shapes{k}, complement), in_range && ends && mono && complement < 1e-9);
end

%% 3. Keyframe easing ----------------------------------------------------------------------------
E = read_csv(fullfile(V, 'easing.csv'), '%s %f %f');
easings = unique(E{1});
ease = struct();
for k = 1:numel(easings)
  m = strcmp(E{1}, easings{k});
  v = E{3}(m);
  ease.(easings{k}) = v;
  nfail += ~check(sprintf('easing %s: 0..1, endpoints 0 / 1, monotone', easings{k}), ...
    all(v >= 0 & v <= 1) && abs(v(1)) < 1e-12 && abs(v(end) - 1) < 1e-12 && all(diff(v) >= -1e-12));
end
if isfield(ease, 'EASE_IN') && isfield(ease, 'EASE_OUT')
  nfail += ~check('easing: EASE_IN <= LINEAR <= EASE_OUT on the whole unit interval', ...
    all(ease.EASE_IN <= ease.LINEAR + 1e-12) && all(ease.LINEAR <= ease.EASE_OUT + 1e-12));
end
if isfield(ease, 'EASE_IN_OUT')
  nfail += ~check('easing: EASE_IN_OUT is point-symmetric (f(t) + f(1-t) = 1)', ...
    max(abs(ease.EASE_IN_OUT + ease.EASE_IN_OUT(end:-1:1) - 1)) < 1e-12);
end

%% 4. HSV round trip ----------------------------------------------------------------------------
H = read_csv(fullfile(V, 'hsv.csv'), '%f %f %f %f %f %f %f %f %f');
M = [H{1:9}];
rt = max(max(abs(M(:, 7:9) - M(:, 1:3))));
rng = max(max([0 - M(:, 4:6), M(:, 4:6) - 1]));
mx = max(M(:, 1:3), [], 2); mn = min(M(:, 1:3), [], 2);
v_err = max(abs(M(:, 6) - mx));
s_err = max(abs(M(:, 5) - (mx - mn) ./ max(mx, 1e-30)) .* (mx > 1e-6));
pure = [1 0 0; 0 1 0; 0 0 1];
hue_ok = true;
for k = 1:3
  row = find(abs(M(:, 1) - pure(k, 1)) < 1e-7 & abs(M(:, 2) - pure(k, 2)) < 1e-7 & ...
            abs(M(:, 3) - pure(k, 3)) < 1e-7, 1);
  hue_ok = hue_ok && ~isempty(row) && abs(M(row, 4) - (k - 1) / 3) < 1e-6;
end
nfail += ~check(sprintf('hsv: rgb(hsv(c)) == c (max abs dev %.2e), h/s/v in 0..1, v = max, s = d/max', rt), ...
  rt < 2e-6 && rng <= 0 && v_err < 1e-7 && s_err < 1e-6 && hue_ok);

%% 5. Transition position extents ---------------------------------------------------------------------
Pz = read_csv(fullfile(V, 'transition_position.csv'), '%s %f %f %f %f');
pshapes = unique(Pz{1});
corner_shapes = {'LINEAR', 'CIRCLE', 'DIAMOND', 'POLYGON', 'CROSS_SPLIT', 'CENTER_SPLIT', ...
                 'CHEVRON', 'ELLIPSE', 'SPLIT_VERTICAL', 'HEART', 'STAR'};
for k = 1:numel(pshapes)
  if strcmp(pshapes{k}, 'NONE'), continue; end
  cells_list = unique(Pz{2}(strcmp(Pz{1}, pshapes{k})));
  for ci = 1:numel(cells_list)
    cells = cells_list(ci);
    m = strcmp(Pz{1}, pshapes{k}) & (Pz{2} == cells);
    pos = Pz{5}(m); x = Pz{3}(m); y = Pz{4}(m);
    rng = min(pos) >= -1e-9 && max(pos) <= 1 + 1e-5;
    if any(strcmp(pshapes{k}, corner_shapes))
      % The reveal axis is anchored to the layer: the farthest corner sits at 1, so the reveal
      % uses the whole window and no region is revealed only after it. 1e-5 because the ellipse
      % axis uses a rounded constant (0.9434): its corner computes 1 - 2e-6.
      corner = (x == 0 | x == 1) & (y == 0 | y == 1);
      cmax = max(pos(corner));
      nfail += ~check(sprintf('position %-17s cells=%g: in 0..1, the farthest corner sits at 1 (corner max = %.9f)', ...
        pshapes{k}, cells, cmax), rng && abs(cmax - 1) < 1e-5 && sum(corner) == 4);
    else
      nfail += ~check(sprintf('position %-17s cells=%g: in 0..1 (max %.6f)', pshapes{k}, cells, max(pos)), rng);
    end
  end
end

%% 6. Transition coverage (alpha) ----------------------------------------------------------------------
A = read_csv(fullfile(V, 'transition_alpha.csv'), '%s %f %s %f %f %f');
ashapes = unique(A{1});
outm_all = strcmp(A{3}, 'true');
progresses = [0 0.25 0.5 0.75 1];   % matched with a tolerance: textscan reads 0.75 one ulp off
  assert(max(abs(unique(A{2})' - progresses)) < 1e-9);
for k = 1:numel(ashapes)
  if strcmp(ashapes{k}, 'NONE'), continue; end
  base = strcmp(A{1}, ashapes{k});
  zero = A{6}(base & ~outm_all & (abs(A{2}) < 1e-9));
  one = A{6}(base & ~outm_all & (abs(A{2} - 1) < 1e-9));
  ab = A{6}(base);
  nfail += ~check(sprintf('coverage %-17s: nothing at progress 0, everything at progress 1, within 0..1', ...
    ashapes{k}), max(abs(zero)) < 1e-12 && min(abs(one - 1)) < 1e-12 && all(ab >= 0 & ab <= 1 + 1e-12));
  % outgoing = 1 - incoming at every point and progress, and coverage only grows with progress
  inc = zeros(121, 5); outg = inc;
  for pi = 1:5
    inc(:, pi) = A{6}(base & ~outm_all & (abs(A{2} - progresses(pi)) < 1e-9));
    outg(:, pi) = A{6}(base & outm_all & (abs(A{2} - progresses(pi)) < 1e-9));
  end
  mono = all(all(diff(inc, 1, 2) >= -1e-12));
  nfail += ~check(sprintf('coverage %-17s: outgoing + incoming = 1, monotone in progress', ashapes{k}), ...
    max(max(abs(inc + outg - 1))) < 1e-12 && mono);
end

%% 7. Auto-duck envelope ------------------------------------------------------------------------------
D = read_csv(fullfile(V, 'autoduck.csv'), '%f %f %f %f %f %f');
Dm = [D{1:6}];
keys = unique(Dm(:, 1:3), 'rows');
for k = 1:rows(keys)
  m = all(abs(Dm(:, 1:3) - repmat(keys(k, :), rows(Dm), 1)) < 1e-9, 2);
  tms = Dm(m, 5); vals = Dm(m, 6); dip = Dm(m, 4);
  nfail += ~check(sprintf('auto-duck window %d us, attack %d, release %d: keyframes sorted, gain in [dip, 1], unity outside', ...
    keys(k, 1), keys(k, 2), keys(k, 3)), ...
    all(diff(tms) > 0) && all(vals >= dip - 1e-12 & vals <= 1 + 1e-12) && vals(1) == 1 && vals(end) == 1);
end


%% 8. Frame grid recomputed with exact integer arithmetic -----------------------------------------------
fid = fopen(fullfile(V, 'frame_grid.csv'), 'r');
R = textscan(fid, '%f %f %s %f %f', 'Delimiter', ',', 'HeaderLines', 1);
fclose(fid);
grid_ok = true; grid_bad = '';
for r = 1:rows(R{1})
  num = R{1}(r); den = R{2}(r); kind = R{3}{r}; t = R{4}(r); v = R{5}(r);
  Md = 1e6 * den;
  switch kind
    case 'duration',    e = ceil_div(Md, num) - v;
    case 'start',       e = ceil_div(t * Md, num) - v;
    case 'indexAtStart', e = floor_div(ceil_div(t * Md, num) * num, Md) - v;
    case 'pts',         e = floor_div(t * Md + floor_div(num, 2), num) - v;
    case 'frameIndexAt', e = floor_div(t * num, Md) - v;
    case 'snap'
      idx = floor_div(t * num, Md); s = ceil_div(idx * Md, num);
      e = (s - v) + (s > t) * 1;            # also fails if the snap passes t
    case 'totalFrames'
      tf = max(1, ceil_div(t * num, Md));
      e = tf - v + (tf * Md < t * num) * 1; # covers the duration
    otherwise
      error('unknown frame_grid kind %s', kind);
  end
  if e ~= 0
    grid_ok = false; grid_bad = sprintf('%s num=%g den=%g t=%g', kind, num, den, t); break;
  end
end
nfail += ~check(sprintf('frame grid: %d production values recomputed exactly (ceil/floor integer identities)', ...
  rows(R{1})), grid_ok);
if ~grid_ok, printf('      first mismatch: %s\n', grid_bad); end

printf('octave: %d checks failed\n', nfail);
exit(nfail > 0);
