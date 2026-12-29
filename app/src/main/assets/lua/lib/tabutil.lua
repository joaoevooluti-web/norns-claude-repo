-- tabutil: utilitários de tabelas (compatível com o 'tab' do norns)
local tab = {}

function tab.count(t)
  local n = 0
  for _ in pairs(t) do n = n + 1 end
  return n
end

function tab.contains(t, value)
  for _, v in pairs(t) do
    if v == value then return true end
  end
  return false
end

function tab.key(t, value)
  for k, v in pairs(t) do
    if v == value then return k end
  end
  return nil
end

function tab.keys(t)
  local r = {}
  for k, _ in pairs(t) do r[#r + 1] = k end
  return r
end

function tab.invert(t)
  local r = {}
  for k, v in pairs(t) do r[v] = k end
  return r
end

function tab.gather(...)
  local r = {}
  local args = {...}
  for i = 1, #args do
    local t = args[i]
    if type(t) == "table" then
      for _, v in ipairs(t) do r[#r + 1] = v end
    end
  end
  return r
end

function tab.print(t)
  if type(t) ~= "table" then print(tostring(t)) return end
  local keys = {}
  for k, _ in pairs(t) do keys[#keys + 1] = k end
  table.sort(keys, function(a, b) return tostring(a) < tostring(b) end)
  for _, k in ipairs(keys) do print(tostring(k) .. "\t" .. tostring(t[k])) end
end

-- iterador em ordem alfabética das chaves
function tab.sort(t)
  local keys = {}
  for k, _ in pairs(t) do keys[#keys + 1] = k end
  table.sort(keys, function(a, b) return tostring(a) < tostring(b) end)
  local i = 0
  return function()
    i = i + 1
    if keys[i] ~= nil then return keys[i], t[keys[i]] end
  end
end

-- Mesmo formato de arquivo do norns (lib/tabutil.lua): uma lista de tabelas em que cada referência é o índice da
-- tabela referida. Assim ciclos e tabelas compartilhadas (ex.: um paramset) são gravados uma única vez.
local function scalar(v)
  local tv = type(v)
  if tv == "string" then return string.format("%q", v) end
  if tv == "boolean" then return tostring(v) end
  if tv == "number" then
    if v ~= v or v == math.huge or v == -math.huge then return "0" end
    return tostring(v)
  end
  return nil
end

function tab.save(t, filename)
  local tables, lookup = {t}, {[t] = 1}
  local function encode(v)
    if type(v) ~= "table" then return scalar(v) end
    if not lookup[v] then
      tables[#tables + 1] = v
      lookup[v] = #tables
    end
    return "{" .. lookup[v] .. "}"
  end
  local out = {"return {\n"}
  local index = 1
  while tables[index] do
    out[#out + 1] = "-- Table: {" .. index .. "}\n{\n"
    for key, value in pairs(tables[index]) do
      local v = encode(value)
      if v then
        local k = encode(key)
        if k then out[#out + 1] = "   [" .. k .. "]=" .. v .. ",\n" end
      end
    end
    out[#out + 1] = "},\n"
    index = index + 1
  end
  out[#out + 1] = "}"
  local f = io.open(filename, "w")
  if not f then return false end
  f:write(table.concat(out))
  f:close()
  return true
end

local function resolve(tables)
  for idx = 1, #tables do
    local moved = {}
    for k, v in pairs(tables[idx]) do
      if type(v) == "table" then tables[idx][k] = tables[v[1]] end
      if type(k) == "table" then moved[#moved + 1] = k end
    end
    for _, k in ipairs(moved) do
      local value = tables[idx][k]
      tables[idx][k] = nil
      tables[idx][tables[k[1]]] = value
    end
  end
  return tables[1]
end

function tab.load(filename)
  local f = io.open(filename, "r")
  if not f then return nil end
  local src = f:read("*a")
  f:close()
  local fn = load(src, "@" .. filename)
  if not fn then return nil end
  local ok, res = pcall(fn)
  if not ok then return nil end
  -- arquivos gravados por versões anteriores do app trazem a tabela direta, sem o marcador
  if type(res) == "table" and string.find(src, "-- Table: {1}", 1, true) then
    local resolved, value = pcall(resolve, res)
    if resolved then return value end
    return nil
  end
  return res
end

return tab
