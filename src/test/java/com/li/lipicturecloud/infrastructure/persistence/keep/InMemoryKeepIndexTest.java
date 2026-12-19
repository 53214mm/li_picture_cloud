package com.li.lipicturecloud.infrastructure.persistence.keep;

class InMemoryKeepIndexTest extends KeepIndexContract {
    @Override InMemoryKeepIndex index() { return new InMemoryKeepIndex(); }
}
