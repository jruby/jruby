require_relative '../../../spec_helper'

describe "IO::Buffer#pread" do
  before :each do
    @path = tmp("io_buffer_pread")
    File.write(@path, "abcdefgh")
    @file = File.open(@path, "r")
    @buffer = IO::Buffer.new(4)
  end

  after :each do
    @buffer.free
    @file.close
    rm_r @path
  end

  it "reads from the given position and returns the number of bytes read" do
    @buffer.pread(@file, 2).should == 4
    @buffer.get_string.should == "cdef"
  end

  it "does not change the position of the IO" do
    @buffer.pread(@file, 2)
    @file.pos.should == 0
  end

  it "returns 0 at the end of the file" do
    @buffer.pread(@file, 8).should == 0
    @buffer.pread(@file, 100).should == 0
  end

  it "returns -errno for a negative position" do
    @buffer.pread(@file, -1).should == -Errno::EINVAL::Errno
  end

  it "returns -errno for an IO not opened for reading" do
    File.open(@path, "w") do |file|
      @buffer.pread(file, 0).should == -Errno::EBADF::Errno
    end
  end

  platform_is_not :windows do
    it "returns -errno for a pipe" do
      IO.pipe do |r, w|
        @buffer.pread(r, 0).should == -Errno::ESPIPE::Errno
      end
    end
  end
end
