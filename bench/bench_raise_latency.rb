# How long a running thread keeps going after Thread#raise is sent to it.
# work = 0: tight loop; work = n: each iteration sorts an n-element array (no Ruby back-edges inside)
work = (ARGV[0] || 0).to_i
rounds = (ARGV[1] || 30).to_i
arr = Array.new(work) { rand(1_000_000) }

def run(arr)
  count = 0
  got = nil
  ready = Queue.new
  t = Thread.new do
    begin
      ready << true
      while true
        count += 1
        arr.sort if arr.size > 0
      end
    rescue StopIteration
      got = [count, Process.clock_gettime(Process::CLOCK_MONOTONIC, :nanosecond)]
    end
  end
  ready.pop
  sleep 0.05
  t.raise(StopIteration)
  # measured once the interrupt is queued, so building the exception in this thread is not counted
  sent = [count, Process.clock_gettime(Process::CLOCK_MONOTONIC, :nanosecond)]
  t.join
  # the target may take the raise before this thread stamps sent; count that as no delay
  [[got[0] - sent[0], 0].max, [(got[1] - sent[1]) / 1000.0, 0].max]
end

10.times { run(arr) } # warm up and JIT
iters, micros = rounds.times.map { run(arr) }.transpose
med = ->(a) { s = a.sort; s[s.size / 2] }
printf("work=%-5d median iterations after raise: %8d  max: %8d   median latency: %10.1f us  max: %10.1f us\n",
       work, med[iters], iters.max, med[micros], micros.max)
