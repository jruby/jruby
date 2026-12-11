require 'jruby'

describe "Kernel#raise" do
  def backtraces_generated
    runtime = JRuby.runtime
    before = runtime.backtrace_count
    yield
    runtime.backtrace_count - before
  end

  it "does not generate a backtrace for a StandardError rescued by `rescue nil`" do
    count = backtraces_generated do
      3.times { raise(RangeError, "x") rescue nil }
    end
    expect(count).to eq(0)
  end

  it "does not generate a backtrace for a StandardError raised in a method and rescued by an empty rescue" do
    raiser = Object.new
    def raiser.go = raise(RangeError, "x")

    count = backtraces_generated do
      3.times do
        begin
          raiser.go
        rescue
        end
      end
    end
    expect(count).to eq(0)
  end

  it "generates a backtrace when the rescued exception is used" do
    count = backtraces_generated do
      3.times { raise(RangeError, "x") rescue $! }
    end
    expect(count).to eq(3)
  end
end
