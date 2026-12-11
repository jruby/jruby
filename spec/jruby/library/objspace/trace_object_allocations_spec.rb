require 'rspec'
require 'rbconfig'
require 'open3'
require 'objspace'

# Allocation tracing needs ObjectSpace enabled at boot (-X+O); spec:jruby runs without it
describe "ObjectSpace.trace_object_allocations" do
  it "warns and records nothing without -X+O" do
    skip "needs ObjectSpace disabled" if JRuby.runtime.object_space_enabled?

    expect {
      ObjectSpace.trace_object_allocations { expect(ObjectSpace.allocation_sourcefile(Object.new)).to be_nil }
    }.to output(/pass -X\+O to enable/).to_stderr
  end

  # objspace.rb defines the methods with JRuby::Util.load_ext; loading it again must not reset tracing
  it "keeps tracing and what it recorded when objspace.rb is loaded again" do
    out, status = Open3.capture2(RbConfig.ruby, '-X+O', '-robjspace', '-e', <<~'RUBY')
      ObjectSpace.trace_object_allocations_start
      a = Object.new; load 'objspace.rb'; b = Object.new
      ObjectSpace.trace_object_allocations_stop
      p [a, b, Object.new].map { ObjectSpace.allocation_sourceline(_1) }
    RUBY

    expect([out, status.success?]).to eq(["[2, 2, nil]\n", true])
  end
end
